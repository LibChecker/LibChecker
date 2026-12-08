# Hidden platform APIs

- `:hidden-api` is compile-only hidden platform API stubs and Rikka Refine
  annotations. Never put runtime app logic here.

Keep stub signatures aligned with the platform members used by callers. Check [app integration rules](../app/AGENTS.md) for hidden API access and R8 keep rules.
