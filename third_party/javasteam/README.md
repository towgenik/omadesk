# JavaSteam (pinned jars)

- Upstream: https://github.com/joshuatam/JavaSteam, branch `gamenative-latest`, commit `433f2ad15c36d5e690a4fe77401ec3f6b960641e`
- License: MIT (see `LICENSE`)
- `app/libs/javasteam-1.8.0.1-26.jar` and `app/libs/javasteam-depotdownloader-1.8.0.1-26.jar` are built
  unmodified from that pinned commit (version `1.8.0.1-26-SNAPSHOT`) so Omadesk does not depend on a
  mutable Maven snapshot repository.
- Omadesk uses these only for optional, opt-in Steam sign-in and downloading Workshop items the
  signed-in account already subscribes to. No GameNative source is included.
