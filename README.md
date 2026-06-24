# jebcli

Command-line APK decompilation helper backed by the adjacent JEB installation.

## Requirements

- JEB home may point to the JEB root containing `bin/app/jeb.jar`, or to the `bin` directory containing `app/jeb.jar`.
- A JDK with `javac` on `PATH` for building. No large IDE is required.

`dist/jebcli.jar` is self-bootstrapping. Run it with `java -jar`; do not manually add `jeb.jar` to the command line classpath. The jar resolves JEB home at startup, then loads JEB runtime classes itself.

JEB home resolution order:

1. `--jeb-home`
2. `JEB_HOME` environment variable
3. `jeb.home` in `jebcli.properties`
4. Current working directory

Persist JEB home in the repository-local config file:

```powershell
java -jar .\dist\jebcli.jar config set jeb.home D:\IT\Android\JEB-5.30.0.202506111623_by_CXV
java -jar .\dist\jebcli.jar config get jeb.home
java -jar .\dist\jebcli.jar config list
```

## Build

From this repository:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\build.ps1
```

Artifacts are written locally:

- `build/classes/`
- `build/sources.txt`
- `dist/jebcli.jar`

Use `-Clean` to remove and rebuild local build outputs:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\build.ps1 -Clean
```

## Run

```powershell
java -jar .\dist\jebcli.jar --apk C:\path\app.apk --out .\out\app
```

The jar resolves JEB home in this order:

1. `--jeb-home`
2. `JEB_HOME`
3. `jeb.home` in `jebcli.properties`
4. Current working directory

If none of those locations contains `bin/app/jeb.jar` or `app/jeb.jar`, startup fails with a validation error.

Equivalent positional form:

```powershell
java -jar .\dist\jebcli.jar C:\path\app.apk .\out\app
```

Progress logging:

- Stage and dex/class summary logs are always printed.
- Exporter callback logs are throttled to at most one line every 5 seconds by default.
- Use `--verbose` to print all exporter callback logs without throttling.

Example:

```powershell
java -jar .\dist\jebcli.jar --verbose --apk C:\path\app.apk --out .\out\app
```

PowerShell wrapper:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\jebcli.ps1 -Apk C:\path\app.apk -Out .\out\app
```

The PowerShell wrapper is optional. It uses the same `java -jar .\dist\jebcli.jar` entrypoint.

The output directory contains:

- `decompiled/`: JEB decompiler exporter output for Dalvik units.
- `resources/`: raw non-DEX APK entries copied from the package, preserving APK-relative paths. Binary XML and `resources.arsc` are not decoded.
- `smali/`: smali-style Dalvik disassembly text exported from JEB DEX units.
- `jeb-projects/`: local JEB project database files used by the headless engines context.
- `metadata.json`: input path, JEB home, status, timestamps, Java/resource/smali output counts, and errors.

## Smoke Checks

Invalid input should fail before JEB analysis:

```powershell
java -jar .\dist\jebcli.jar --apk missing.apk --out .\out\missing
```

Explicit JEB home:

```powershell
java -jar .\dist\jebcli.jar --jeb-home D:\IT\Android\JEB-5.30.0.202506111623_by_CXV --apk C:\path\app.apk --out .\out\app
```

Exit codes:

- `0`: success
- `2`: command-line usage error
- `10`: validation error
- `20`: JEB initialization error
- `30`: analysis error
- `40`: export error
