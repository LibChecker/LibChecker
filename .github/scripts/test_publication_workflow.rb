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

# The summary gate supplements (never replaces) direct release dependencies.
events = workflow.fetch("on") { workflow.fetch(true) } # YAML 1.1
abort "All PRs must get CI Required" unless events.key?("pull_request") && !events["pull_request"]
abort "Manual run must default to verification" unless events.dig("workflow_dispatch", "inputs", "verify_only", "default") == true
abort "Nightly schedule disappeared" unless events.fetch("schedule").any?
abort "Release triggers changed" unless events.dig("push", "branches") == ["master"] &&
  events.dig("push", "tags") == ["[0-9]+.[0-9]+.[0-9]+", "[0-9]+.[0-9]+.[0-9]+.[0-9]+"]
required = jobs.fetch("required")
abort "Required job must inspect all outcomes" unless required["name"] == "CI Required" &&
  required["if"].include?("always()") && required["needs"].sort == %w[android-core build check plan unit] &&
  required["steps"].last["run"].include?("ci_plan.py --ci --verify")
publish = jobs.fetch("publish")
abort "Publication dependencies weakened" unless publish["needs"].sort == %w[android-core build check plan required unit] &&
  publish["if"] == "success() && needs.plan.outputs.profile == 'full' && needs.check.outputs.distribute == 'true'"
distribution = jobs.dig("check", "outputs", "distribute")
abort "Untrusted distribution route" unless distribution.include?("!inputs.verify_only") &&
  distribution.include?("(github.event_name == 'push' || github.event_name == 'workflow_dispatch')") &&
  distribution.include?("(github.ref == 'refs/heads/master' || github.ref_type == 'tag')") &&
  distribution.include?("github.repository == 'LibChecker/LibChecker'")
abort "Both APKs required" unless jobs.dig("build", "strategy", "matrix", "include").map { |v| v["flavor"] }.sort == %w[foss market]
abort "Nightly must not build release APKs" unless jobs.dig("build", "if").include?("github.event_name != 'schedule'")
abort "Lost build evidence" unless jobs.dig("build", "outputs").keys.sort == %w[foss market]
abort "Full diff required" unless jobs.dig("plan", "steps").first.dig("with", "fetch-depth").include?("&& '0'")
device = jobs.fetch("android-core")
abort "Matrix must follow the plan" unless device.dig("strategy", "matrix").include?("fromJSON(needs.plan.outputs.matrix)")
abort "Lost device evidence" unless device.fetch("outputs").keys.sort == %w[core29 core37 detail29 detail37 restore29 restore37]
abort "CI-only version leaked" unless jobs.select { |_, j| j.dig("env", "LC_PR_EMULATOR") }.keys == ["android-core"] &&
  device.dig("env", "LC_PR_EMULATOR") == "${{ github.event_name == 'pull_request' }}"
steps = device["steps"].to_h { |s| [s["id"], s] }
abort "Restore routing changed" unless steps["restore"]["if"].include?("matrix.suite == 'restore' || (matrix.api == 29 && matrix.suite == 'detail')") &&
  steps["restore"]["run"].include?("database_restore.py --managed") && steps["heap"]["run"].include?("--check-api29-heap")
abort "Tests must use offline watchdog and fresh verification" unless steps["instrument"]["run"].include?("android_watchdog.py") &&
  steps["instrument"]["run"].include?("offline=true") && steps["reports"]["run"].include?("--started") &&
  %w[instrument reports].all? { |id| steps[id]["run"].include?('--shard "$SHARD" --profile "$PROFILE"') }
abort "Expected device completion checks" unless %w[heap instrument reports restore].all? do |id|
  steps["done"]["run"].include?("steps.#{id}.outcome")
end


# Exercise the row attestation as Bash would on the runner, including silently skipped steps.
Dir.mktmpdir do |dir|
  output = File.join(dir, "out")
  [[29, "core"], [29, "detail"], [29, "restore"], [37, "core"], [37, "detail"], [37, "restore"]].each do |api, suite|
    expected = suite == "restore" ? [] : %w[instrument reports]
    expected << "heap" if api == 29
    expected << "restore" if suite == "restore" || (api == 29 && suite == "detail")
    [nil, *expected].each do |missing|
      File.write(output, "")
      run = steps["done"].fetch("run").gsub(/\$\{\{ steps\.(\w+)\.outcome \}\}/) do
        key = Regexp.last_match(1)
        expected.include?(key) && key != missing ? "success" : "skipped"
      end
      env = { "API" => api.to_s, "SUITE" => suite, "GITHUB_OUTPUT" => output }
      _, status = Open3.capture2e(env, "bash", "-eo", "pipefail", "-c", run)
      abort "Wrong result for #{api} #{suite} missing #{missing}" unless status.success? == missing.nil?
      abort "Invalid completion marker" unless File.read(output).strip == (missing ? "" : "#{suite}#{api}=ok")
    end
  end
end
