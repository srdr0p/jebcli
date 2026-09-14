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

## Filtering by class or package

Use `--class <glob>` to decompile only matching classes. It is repeatable, and multiple
filters are OR'd together. `.` and `/` both work as package separators, `*` matches any
run of characters, and `?` matches exactly one character.

```powershell
java -jar .\dist\jebcli.jar --apk .\app.apk --out .\out\app --class 'com.example.*'
java -jar .\dist\jebcli.jar --apk .\app.apk --out .\out\app --class 'com.example.*' --class 'com.other.sub.*'
java -jar .\dist\jebcli.jar --apk .\app.apk --out .\out\app --class 'com.example.Foo'
java -jar .\dist\jebcli.jar --apk .\app.apk --out .\out\app --class '*Activity'
```

Matching rules:

- A glob is anchored to the whole class name, so `--class com.example` selects the single
  class `com.example` and `--class Baz` does not match `com.other.Baz`.
- `com.example.*` includes subpackages, because `*` spans package separators.
- Filtering applies to `decompiled/` only. `smali/` and `resources/` stay complete.
- Inner classes come along with their outer class and need no filter of their own.
  JEB nests named inner classes inside the outer class's `.java` file, and emits
  anonymous inner classes as separate `Outer$1.java`-style files that `pkg.*` also
  selects. Verified on `androidx.appcompat.widget`: filtering that package produced
  118 files byte-identical to the unfiltered run, including a 1481-line
  `SearchView.java` carrying 17 nested class declarations.
- The matched count counts outer classes only, so it is lower than the number of
  classes reported by `[3/4] Found ... class(es)`. That gap is inner classes, not
  lost output.

A non-matching filter is not an error: the run succeeds with an empty `decompiled/` tree.
The log line `Filtering classes with <pattern>, matched N class(es)` reports how many
classes a filter selected, which is the quickest way to confirm a glob did what you meant.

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
