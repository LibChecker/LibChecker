# Compatibility shims

- `:compat` owns in-repo compatibility shims, shaded/stubbed third-party API
  surfaces, and source-level workarounds that must keep their original package
  names. Do not put product behavior here.

Check consumers in `:app` when changing a shim. For app-side API compatibility and package readers, see [app guidance](../app/AGENTS.md).
