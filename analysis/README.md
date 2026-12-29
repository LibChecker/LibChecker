# Analysis JVM library

The library owns the statistic catalog models, validation and staged condition
evaluation, plus SDK insight documents, their validation and binary header
reading. Keep it independent of Android, Room, Rules Bundle, UI and networking.

- A missing query result is unknown, even under negation. Resolve cheaper
  evidence first and request each artifact query at most once per evaluation.
- Keep the HTTPS reference parser isolated in `JvmReferenceUrl.kt`. Preserve
  host, user-info and input limits when providing another parser.
- The App bounds JSON before decoding, validates SVG, selects APK members,
  performs IO, resolves labels and displays results. Do not send captured
  fingerprints to remote services. Keep SDK-specific data in LibChecker-Rules.

Run `./gradlew :analysis:test :app:testFossDebugUnitTest` from the project root.
