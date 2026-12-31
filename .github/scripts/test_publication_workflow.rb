require "yaml"
require "tmpdir"
require "open3"
require "fileutils"

def config(path)
  YAML.load_file(File.join(__dir__, "..", path))
end

workflow = config("workflows/android.yml")
jobs = workflow.fetch("jobs")
queue = jobs.fetch("publish").fetch("concurrency")
abort "Publication must retain pending runs" unless queue["group"] == "libchecker-assets-publish" &&
  queue["queue"] == "max" && !queue["cancel-in-progress"]

# Run the real script with a fixture wrapper and APK verifier. No build, signing, or upload.
step = jobs.fetch("build").fetch("steps").find { |item| item["id"] == "apk" }
abort "Unexpected release script" unless step.fetch("run") == 'bash .github/scripts/build_release.sh "${{ matrix.flavor }}"'
script = File.join(__dir__, "build_release.sh")
Dir.mktmpdir do |dir|
  wrapper = File.join(dir, "gradlew")
  File.write(wrapper, <<~'SH')
    #!/usr/bin/env bash
    set -eu
    test -z "${SIGNING_KEY:-}"
    if [[ "$DISTRIBUTE" == true ]]; then
      test "$(cat "$ORG_GRADLE_PROJECT_releaseStoreFile")" = fixture
      test "$(stat -c %a "$ORG_GRADLE_PROJECT_releaseStoreFile")" = 600
    else
      test ! -e "$RUNNER_TEMP/release.jks"
    fi
    echo "$*"
    exit "${GRADLE_EXIT:-0}"
  SH
  File.chmod(0700, wrapper)
  FileUtils.mkdir_p(File.join(dir, ".github/scripts"))
  File.write(File.join(dir, ".github/scripts/read_apk_info.py"), "import sys; print(' '.join(sys.argv[1:]))")
  credentials = {
    "SIGNING_KEY" => "Zml4dHVyZQ==",
    "ORG_GRADLE_PROJECT_releaseStorePassword" => "store",
    "ORG_GRADLE_PROJECT_releaseKeyAlias" => "alias",
    "ORG_GRADLE_PROJECT_releaseKeyPassword" => "key"
  }
  signing = step.fetch("env").except("DISTRIBUTE")
  abort "Signing secrets must only reach distribution builds" unless
    step.dig("env", "DISTRIBUTE") == "${{ needs.check.outputs.distribute }}" &&
    signing.keys.sort == credentials.keys.sort &&
    signing.values.all? { |v| v.include?("needs.check.outputs.distribute == 'true' && secrets.") }
  env = credentials.merge("RUNNER_TEMP" => dir, "DISTRIBUTE" => "true",
                          "GITHUB_REF_TYPE" => "tag", "GITHUB_REF_NAME" => "2.5.6")
  run = lambda do |values, flavor = "foss"|
    output, status = Open3.capture2e(values, "bash", script, flavor, chdir: dir)
    abort "Temporary signing key leaked" if File.exist?(File.join(dir, "release.jks"))
    [output, status.exitstatus]
  end
  credentials.each_key do |key|
    output, status = run.call(env.merge(key => ""))
    abort "Missing #{key} did not stop publication" unless status == 1 && output.include?(key)
  end
  abort "Gradle failure ignored" unless run.call(env.merge("GRADLE_EXIT" => "42")).last == 42
  local = env.merge(credentials.transform_values { "" }).merge("DISTRIBUTE" => "false")
  %w[foss market].each do |flavor|
    suffix = "#{flavor.capitalize}Release"
    directory = "app/build/outputs/distribution/#{flavor}Release"
    %w[tag branch].each do |ref|
      args = "--non-interactive app:distribute#{suffix}"
      args += " -PpublicationTag=2.5.6" if ref == "tag"
      verify = "#{directory} #{flavor} --info #{directory}/release-info.json --publication"
      output, status = run.call(env.merge("GITHUB_REF_TYPE" => ref), flavor)
      abort "Invalid #{ref} distribution: #{output}" unless status == 0 && output.lines(chomp: true) == [args, verify]
    end
    args = "--non-interactive app:assemble#{suffix}"
    args += " -x :app:uploadCrashlyticsMappingFileMarketRelease" if flavor == "market"
    verify = "app/build/outputs/apk/#{flavor}/release #{flavor} --info app/build/outputs/release-info.json"
    output, status = run.call(local, flavor)
    abort "Invalid verification: #{output}" unless status == 0 && output.lines(chomp: true) == [args, verify]
  end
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
release = config("workflows/publish.yml")
triggers = release.fetch("on") { release.fetch(true) }
abort "Publishing must only be called through the gate" unless publish["uses"] == "./.github/workflows/publish.yml" &&
  triggers.keys == ["workflow_call"] && publish.fetch("secrets").keys.sort == %w[PERSONAL_ACCESS_TOKEN TELEGRAM_TO TELEGRAM_TOKEN] &&
  triggers.dig("workflow_call", "secrets").keys.sort == publish["secrets"].keys.sort
release_steps = release.fetch("jobs").fetch("publish").fetch("steps")
downloads = release_steps.filter_map { |s| s.dig("with", "name") if s["uses"]&.start_with?("actions/download-artifact@") }
abort "Both APKs must be downloaded" unless downloads.sort == %w[Foss Market]
commands = release_steps.filter_map { |s| s["run"] }
abort "Verify both APKs and push atomically before notification" unless
  commands.index("python3 .github/scripts/prepare_release_assets.py") < commands.index("bash .github/scripts/publish_assets.sh") &&
  commands.index("bash .github/scripts/publish_assets.sh") < commands.index("bash .github/scripts/send_telegram.sh") &&
  release_steps.last["if"] == "success() && github.ref == 'refs/heads/master'"
distribution = jobs.dig("check", "outputs", "distribute")
abort "Untrusted distribution route" unless distribution.include?("!inputs.verify_only") &&
  distribution.include?("(github.event_name == 'push' || github.event_name == 'workflow_dispatch')") &&
  distribution.include?("(github.ref == 'refs/heads/master' || github.ref_type == 'tag')") &&
  distribution.include?("github.repository == 'LibChecker/LibChecker'")
flavors = jobs.dig("build", "strategy", "matrix", "include")
abort "Both APKs required" unless flavors.map { |v| v.values_at("flavor", "artifact_name") }.sort == [%w[foss Foss], %w[market Market]]
abort "Nightly must not build release APKs" unless jobs.dig("build", "if").include?("github.event_name != 'schedule'")
abort "Lost build evidence" unless jobs.dig("build", "outputs").keys.sort == %w[foss market]
abort "Full diff required" unless jobs.dig("plan", "steps").first.dig("with", "fetch-depth").include?("&& '0'")
device = jobs.fetch("android-core")
abort "Matrix must follow the plan" unless device.dig("strategy", "matrix").include?("fromJSON(needs.plan.outputs.matrix)")
abort "Lost device evidence" unless device.fetch("outputs").keys.sort == %w[core29 core37 detail29 detail37 restore29 restore37]
abort "CI-only version leaked" unless jobs.select { |_, j| j.dig("env", "LC_PR_EMULATOR") }.keys == ["android-core"] &&
  device.dig("env", "LC_PR_EMULATOR") == "${{ github.event_name == 'pull_request' }}"
steps = device["steps"].to_h { |s| [s["id"], s] }
action = config("actions/android-tests/action.yml")
tests = action.dig("runs", "steps").to_h { |s| [s["id"], s] }
abort "Device results must reflect the actual steps" unless steps.dig("tests", "uses") == "$/.github/actions/android-tests" &&
  action.dig("outputs", "avd_home", "value") == "${{ steps.prepare.outputs.avd_home }}" &&
  %w[prepare heap instrument reports].all? { |id| action.dig("outputs", id, "value") == "${{ steps.#{id}.outcome }}" }
restore = steps.fetch("restore")
abort "Restore routing changed" unless restore["if"].include?("matrix.suite == 'restore' || (matrix.api == 29 && matrix.suite == 'detail')") &&
  restore["if"].include?("!cancelled() && steps.tests.outputs.prepare == 'success'") &&
  restore["if"].include?("matrix.api != 29 || steps.tests.outputs.heap == 'success'") &&
  restore.dig("env", "ANDROID_AVD_HOME") == "${{ steps.tests.outputs.avd_home }}" &&
  restore["timeout-minutes"] == 10 && restore["run"].include?("database_restore.py --managed") &&
  tests["heap"]["run"] == "bash .github/scripts/check_api29_heap.sh"
abort "Tests must use offline watchdog and fresh verification" unless tests["instrument"]["run"].include?("android_watchdog.py") &&
  tests["instrument"]["run"].include?("offline=true") && tests["reports"]["run"].include?("--started") &&
  %w[instrument reports].all? { |id| tests[id]["run"].include?('--shard "$SHARD" --profile "$PROFILE"') }

# Exercise the row attestation as Bash would on the runner, including silently skipped steps.
Dir.mktmpdir do |dir|
  output = File.join(dir, "out")
  [[29, "core"], [29, "detail"], [29, "restore"], [37, "core"], [37, "detail"], [37, "restore"]].each do |api, suite|
    expected = suite == "restore" ? [] : %w[instrument reports]
    expected << "heap" if api == 29
    expected << "restore" if suite == "restore" || (api == 29 && suite == "detail")
    [nil, *expected].each do |missing|
      File.write(output, "")
      run = steps["done"].fetch("run").gsub(/\$\{\{ steps\.(?:tests\.outputs\.(\w+)|(restore)\.outcome) \}\}/) do
        key = Regexp.last_match(1) || Regexp.last_match(2)
        expected.include?(key) && key != missing ? "success" : "skipped"
      end
      env = { "API" => api.to_s, "SUITE" => suite, "GITHUB_OUTPUT" => output }
      _, status = Open3.capture2e(env, "bash", "-eo", "pipefail", "-c", run)
      abort "Wrong result for #{api} #{suite} missing #{missing}" unless status.success? == missing.nil?
      abort "Invalid completion marker" unless File.read(output).strip == (missing ? "" : "#{suite}#{api}=ok")
    end
  end
end
