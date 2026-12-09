require "yaml"
require "tmpdir"
require "open3"

workflow = YAML.load_file(File.join(__dir__, "../workflows/android.yml"))
jobs = workflow.fetch("jobs")
queue = jobs.fetch("publish").fetch("concurrency")
abort "Publication must retain pending runs" unless queue["queue"] == "max" && !queue["cancel-in-progress"]

# Exercise the actual signing step. Stop at Gradle so no build or upload runs.
step = jobs.fetch("build").fetch("steps").find { |item| item["name"] == "Build and verify release APK" }
script = step.fetch("run").gsub(/\$\{\{ matrix\.\w+ \}\}/, "fixture")
Dir.mktmpdir do |dir|
  wrapper = File.join(dir, "gradlew")
  File.write(wrapper, <<~'SH')
    #!/bin/bash
    if [[ "$DISTRIBUTE" == true ]]; then
      [[ $(cat "$ORG_GRADLE_PROJECT_releaseStoreFile") == fixture ]] || exit 1
      [[ "$*" == *-PpublicationTag=2.5.6* ]] || exit 1
    fi
    exit 42
  SH
  File.chmod(0700, wrapper)
  credentials = {
    "SIGNING_KEY" => "Zml4dHVyZQ==",
    "ORG_GRADLE_PROJECT_releaseStorePassword" => "store",
    "ORG_GRADLE_PROJECT_releaseKeyAlias" => "alias",
    "ORG_GRADLE_PROJECT_releaseKeyPassword" => "key"
  }
  env = credentials.merge("RUNNER_TEMP" => dir, "DISTRIBUTE" => "true",
                          "GITHUB_REF_TYPE" => "tag", "GITHUB_REF_NAME" => "2.5.6")
  run = lambda do |values|
    output, status = Open3.capture2e(values, "bash", "-eo", "pipefail", "-c", script, chdir: dir)
    abort "Temporary signing key leaked" if File.exist?(File.join(dir, "release.jks"))
    [output, status.exitstatus]
  end
  credentials.each_key do |key|
    output, status = run.call(env.merge(key => ""))
    abort "Missing #{key} did not stop publication" unless status == 1 && output.include?(key)
  end
  abort "Tag signing setup failed" unless run.call(env).last == 42
  local = env.merge(credentials.transform_values { "" }).merge("DISTRIBUTE" => "false")
  abort "Verification unexpectedly needs signing secrets" unless run.call(local).last == 42
end
