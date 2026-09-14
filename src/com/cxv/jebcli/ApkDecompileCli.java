package com.cxv.jebcli;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.apache.commons.configuration2.BaseConfiguration;

import com.pnfsoftware.jeb.core.Artifact;
import com.pnfsoftware.jeb.core.ICoreContext;
import com.pnfsoftware.jeb.core.IEnginesContext;
import com.pnfsoftware.jeb.core.ILiveArtifact;
import com.pnfsoftware.jeb.core.IRuntimeProject;
import com.pnfsoftware.jeb.core.JebCoreService;
import com.pnfsoftware.jeb.core.dao.IDataProvider;
import com.pnfsoftware.jeb.core.dao.IFileDatabase;
import com.pnfsoftware.jeb.core.dao.IFileStore;
import com.pnfsoftware.jeb.core.dao.impl.DataProvider;
import com.pnfsoftware.jeb.core.dao.impl.JDB2Manager;
import com.pnfsoftware.jeb.core.dao.impl.SimpleFSFileStore;
import com.pnfsoftware.jeb.core.input.FileInput;
import com.pnfsoftware.jeb.core.properties.IConfiguration;
import com.pnfsoftware.jeb.core.properties.impl.CommonsConfigurationWrapper;
import com.pnfsoftware.jeb.core.units.UnitUtil;
import com.pnfsoftware.jeb.core.units.code.CodeUtil;
import com.pnfsoftware.jeb.core.units.code.DecompilerExporter;
import com.pnfsoftware.jeb.core.units.code.ICodeClass;
import com.pnfsoftware.jeb.core.units.code.ICodeUnit;
import com.pnfsoftware.jeb.core.units.code.IDecompilerUnit;
import com.pnfsoftware.jeb.core.units.code.android.IDexUnit;
import com.pnfsoftware.jeb.core.util.DecompilerHelper;
import com.pnfsoftware.jeb.util.base.ProgressCallbackAdapter;

public final class ApkDecompileCli {
    private static final String CONFIG_FILE_NAME = "jebcli.properties";
    private static final String CONFIG_JEB_HOME = "jeb.home";
    private static final int EXIT_OK = 0;
    private static final int EXIT_USAGE = 2;
    private static final int EXIT_VALIDATION = 10;
    private static final int EXIT_JEB_INIT = 20;
    private static final int EXIT_ANALYSIS = 30;
    private static final int EXIT_EXPORT = 40;

    public static void main(String[] args) {
        int exitCode = new ApkDecompileCli().run(args);
        if(exitCode != EXIT_OK) {
            System.exit(exitCode);
        }
    }

    private int run(String[] args) {
        Instant startedAt = Instant.now();
        RunMetadata metadata = new RunMetadata(startedAt);

        try {
            CliOptions options = CliOptions.parse(args);
            if(options.help) {
                printUsage();
                return EXIT_OK;
            }

            Path baseDir = options.cwd == null ? Path.of("").toAbsolutePath().normalize() : options.cwd.toAbsolutePath().normalize();
            Path configPath = options.configPath == null ? baseDir.resolve(CONFIG_FILE_NAME) : resolveAgainst(baseDir, options.configPath);

            if(options.configCommand != null) {
                return runConfigCommand(options, configPath, baseDir);
            }

            options.inputApk = resolveAgainst(baseDir, options.inputApk);
            options.outputDir = resolveAgainst(baseDir, options.outputDir);
            if(options.jebHome != null) {
                options.jebHome = resolveAgainst(baseDir, options.jebHome);
            }
            metadata.inputApk = options.inputApk.toAbsolutePath().normalize().toString();
            metadata.outputDir = options.outputDir.toAbsolutePath().normalize().toString();

            Path jebHome = null;
            ValidationException jebHomeError = null;
            try {
                jebHome = resolveJebHome(options.jebHome, configPath, baseDir);
                metadata.jebHome = jebHome.toString();
            }
            catch(ValidationException e) {
                jebHomeError = e;
            }

            validateInput(options.inputApk);
            if(jebHomeError != null) {
                throw jebHomeError;
            }
            Pattern classPattern = options.classFilters.isEmpty() ? null : buildClassPattern(options.classFilters);
            Path outputRoot = options.outputDir.toAbsolutePath().normalize();
            Path decompiledDir = outputRoot.resolve("decompiled");
            Path resourcesDir = outputRoot.resolve("resources");
            Path smaliDir = outputRoot.resolve("smali");
            Files.createDirectories(decompiledDir);
            Files.createDirectories(resourcesDir);
            Files.createDirectories(smaliDir);

            System.out.printf("Input APK: %s%n", metadata.inputApk);
            System.out.printf("Output: %s%n", metadata.outputDir);
            System.out.printf("JEB home: %s%n", metadata.jebHome);
            System.out.println("[1/4] Initializing JEB");

            DecompileResult result = decompile(options.inputApk.toFile(), outputRoot, decompiledDir.toFile(),
                    resourcesDir, smaliDir, jebHome, metadata, options.verbose, classPattern);
            metadata.status = result.success ? "success" : "export_failed";
            metadata.dexUnits = result.dexUnits;
            metadata.generatedFiles = result.generatedFiles;
            metadata.resourceFiles = result.resourceFiles;
            metadata.smaliFiles = result.smaliFiles;
            metadata.finishedAt = Instant.now();
            System.out.println("[4/4] Writing metadata");
            writeMetadata(outputRoot.resolve("metadata.json"), metadata);

            if(!result.success) {
                System.err.println("Decompilation export failed; see metadata.json for details.");
                return EXIT_EXPORT;
            }

            System.out.printf("Decompiled %d Dalvik unit(s), generated %d file(s).%n",
                    result.dexUnits, result.generatedFiles);
            System.out.printf("Exported %d resource file(s), %d smali file(s).%n",
                    result.resourceFiles, result.smaliFiles);
            return EXIT_OK;
        }
        catch(UsageException e) {
            System.err.println(e.getMessage());
            System.err.println();
            printUsage();
            return EXIT_USAGE;
        }
        catch(ValidationException e) {
            System.err.println("Validation failed: " + e.getMessage());
            metadata.status = "validation_failed";
            metadata.addError("validation", e.getMessage());
            metadata.finishedAt = Instant.now();
            writeMetadataQuietly(metadata);
            return EXIT_VALIDATION;
        }
        catch(JebInitException e) {
            System.err.println("JEB initialization failed: " + e.getMessage());
            metadata.status = "jeb_init_failed";
            metadata.addError("jeb_init", e.getMessage());
            metadata.addError("jeb_init_trace", stackTrace(e));
            metadata.finishedAt = Instant.now();
            writeMetadataQuietly(metadata);
            return EXIT_JEB_INIT;
        }
        catch(AnalysisException e) {
            System.err.println("Analysis failed: " + e.getMessage());
            metadata.status = "analysis_failed";
            metadata.addError("analysis", e.getMessage());
            metadata.addError("analysis_trace", stackTrace(e));
            metadata.finishedAt = Instant.now();
            writeMetadataQuietly(metadata);
            return EXIT_ANALYSIS;
        }
        catch(ExportException e) {
            System.err.println("Export failed: " + e.getMessage());
            metadata.status = "export_failed";
            metadata.addError("export", e.getMessage());
            metadata.addError("export_trace", stackTrace(e));
            metadata.finishedAt = Instant.now();
            writeMetadataQuietly(metadata);
            return EXIT_EXPORT;
        }
        catch(Exception e) {
            System.err.println("Unexpected failure: " + e.getMessage());
            metadata.status = "unexpected_failed";
            metadata.addError("unexpected", e.toString());
            metadata.finishedAt = Instant.now();
            writeMetadataQuietly(metadata);
            return EXIT_ANALYSIS;
        }
    }

    private DecompileResult decompile(File apk, Path outputRoot, File decompiledDir, Path resourcesDir,
            Path smaliDir, Path jebHome, RunMetadata metadata, boolean verbose, Pattern classPattern)
            throws JebInitException, AnalysisException, ExportException {
        ICoreContext core;
        try {
            core = JebCoreService.getInstance(readLicenseKey(jebHome));
        }
        catch(Exception e) {
            throw new JebInitException(e);
        }

        IEnginesContext engines = null;
        IRuntimeProject project = null;
        try {
            engines = core.createEnginesContext(createDataProvider(outputRoot), null);
            if(engines == null) {
                throw new JebInitException("JEB did not create an engines context");
            }

            System.out.println("[2/4] Loading APK");
            project = engines.loadProject("jebcli-" + System.currentTimeMillis());
            ILiveArtifact artifact = project.processArtifact(new Artifact(apk.getName(), new FileInput(apk)));
            if(artifact == null) {
                throw new AnalysisException("JEB returned no live artifact");
            }

            List<IDexUnit> dexUnits = project.findUnits(IDexUnit.class);
            if(dexUnits.isEmpty()) {
                throw new AnalysisException("No Dalvik units were found in the APK");
            }
            int totalClasses = 0;
            for(IDexUnit dexUnit: dexUnits) {
                totalClasses += countClasses(dexUnit);
            }
            System.out.printf("[3/4] Found %d dex unit(s), %d class(es)%n", dexUnits.size(), totalClasses);
            System.out.println("[3/4] Exporting resources");

            ExportStageResult resourceResult = exportResources(apk.toPath(), resourcesDir, metadata);
            int generatedFiles = 0;
            int smaliFiles = 0;
            boolean allExportsOk = true;
            int completedClasses = 0;
            if(!resourceResult.success) {
                allExportsOk = false;
            }
            for(int dexIndex = 0; dexIndex < dexUnits.size(); dexIndex++) {
                IDexUnit dexUnit = dexUnits.get(dexIndex);
                int dexClasses = countClasses(dexUnit);
                int startClass = completedClasses + 1;
                int endClass = completedClasses + dexClasses;
                if(dexClasses > 0) {
                    System.out.printf("[3/4] Dex %d/%d: %s, classes %d-%d/%d (%d class(es))%n",
                            dexIndex + 1, dexUnits.size(), dexUnit.getName(), startClass, endClass, totalClasses, dexClasses);
                }
                else {
                    System.out.printf("[3/4] Dex %d/%d: %s, class count unavailable%n",
                            dexIndex + 1, dexUnits.size(), dexUnit.getName());
                }
                if(!dexUnit.isProcessed() && !dexUnit.process()) {
                    metadata.addError("analysis", "Could not process unit " + dexUnit.getName());
                    allExportsOk = false;
                    completedClasses = endClass;
                    continue;
                }

                IDecompilerUnit decompiler = DecompilerHelper.getDecompiler(dexUnit);
                if(decompiler == null) {
                    metadata.addError("export", "No decompiler available for unit " + dexUnit.getName());
                    allExportsOk = false;
                    completedClasses = endClass;
                    continue;
                }

                File unitOut = new File(decompiledDir, sanitize(UnitUtil.buildFullyQualifiedUnitPath(dexUnit, true, "_")));
                DecompilerExporter exporter = decompiler.getExporter();
                exporter.setOutputFolder(unitOut);
                if(classPattern != null) {
                    exporter.setSignaturePattern(classPattern);
                    System.out.printf("[3/4] Filtering classes with %s, matched %d class(es)%n",
                            classPattern.pattern(),
                            collectMatchingClassAddresses(dexUnit, classPattern).size());
                }
                final long[] lastProgressLogAt = {0L};
                exporter.setCallback(new ProgressCallbackAdapter() {
                    @Override
                    public void message(int id, String msg) {
                        if(msg == null || msg.isBlank()) {
                            return;
                        }
                        if(verbose) {
                            System.out.printf("[3/4] %s%n", msg.trim());
                            return;
                        }
                        long now = System.currentTimeMillis();
                        if(now - lastProgressLogAt[0] >= 5_000L) {
                            lastProgressLogAt[0] = now;
                            System.out.printf("[3/4] %s%n", msg.trim());
                        }
                    }
                });
                boolean exported = exporter.export();
                generatedFiles += exporter.getGeneratedFileCount();
                for(Map.Entry<String, String> error: exporter.getErrors().entrySet()) {
                    metadata.addError("export", error.getKey() + ": " + error.getValue());
                }
                if(!exported || !exporter.getErrors().isEmpty()) {
                    allExportsOk = false;
                }

                ExportStageResult smaliResult = exportSmali(dexUnit, smaliDir, metadata);
                smaliFiles += smaliResult.fileCount;
                if(!smaliResult.success) {
                    allExportsOk = false;
                }
                completedClasses = endClass;
            }

            DecompileResult result = new DecompileResult();
            result.dexUnits = dexUnits.size();
            result.generatedFiles = generatedFiles;
            result.resourceFiles = resourceResult.fileCount;
            result.smaliFiles = smaliFiles;
            result.success = allExportsOk;
            return result;
        }
        catch(JebInitException | AnalysisException e) {
            throw e;
        }
        catch(IOException e) {
            throw new ExportException(e);
        }
        catch(Exception e) {
            throw new AnalysisException(e);
        }
        finally {
            if(engines != null && project != null) {
                try {
                    engines.unloadProject(project.getKey());
                }
                catch(Exception e) {
                    metadata.addError("cleanup", e.toString());
                }
            }
            if(engines != null) {
                try {
                    core.closeEnginesContext(engines);
                }
                catch(Exception e) {
                    metadata.addError("cleanup", e.toString());
                }
            }
            try {
                core.close();
            }
            catch(Exception e) {
                metadata.addError("cleanup", e.toString());
            }
        }
    }

    private static int countClasses(IDexUnit dexUnit) {
        try {
            List<?> classes = dexUnit.getClasses();
            return classes == null ? 0 : classes.size();
        }
        catch(Exception e) {
            return 0;
        }
    }

    /**
     * Build the JEB exporter signature pattern from --class globs.
     *
     * JEB matches the pattern against each class address, which is the JVM type
     * descriptor of the class, e.g. "Lcom/example/Foo;". Matching uses find(),
     * so the compiled regex is anchored explicitly here.
     */
    private static Pattern buildClassPattern(List<String> classFilters) throws ValidationException {
        StringBuilder sb = new StringBuilder();
        for(String filter: classFilters) {
            String glob = filter.trim();
            if(glob.isEmpty()) {
                throw new ValidationException("Empty --class filter");
            }
            if(sb.length() > 0) {
                sb.append('|');
            }
            sb.append(translateGlob(glob));
        }
        String regex = "^L" + (classFilters.size() > 1 ? "(?:" + sb + ")" : sb) + ";$";
        try {
            return Pattern.compile(regex);
        }
        catch(PatternSyntaxException e) {
            throw new ValidationException("Invalid --class filter: " + e.getMessage());
        }
    }

    /**
     * Translate a user-facing class glob into a regex fragment matched against the
     * slash-separated body of a JVM type descriptor. '.' and '/' are interchangeable
     * separators in the input; '*' spans any characters; '?' matches one character.
     */
    private static String translateGlob(String glob) {
        StringBuilder sb = new StringBuilder();
        StringBuilder literal = new StringBuilder();
        for(int i = 0; i < glob.length(); i++) {
            char ch = glob.charAt(i);
            String replacement = null;
            switch(ch) {
            case '*':
                replacement = ".*";
                break;
            case '?':
                replacement = ".";
                break;
            case '.':
            case '/':
                replacement = "/";
                break;
            default:
                literal.append(ch);
                continue;
            }
            if(literal.length() > 0) {
                sb.append(Pattern.quote(literal.toString()));
                literal.setLength(0);
            }
            sb.append(replacement);
        }
        if(literal.length() > 0) {
            sb.append(Pattern.quote(literal.toString()));
        }
        return sb.toString();
    }

    /** Return the class addresses matching the filters, for logging and diagnostics. */
    private static List<String> collectMatchingClassAddresses(ICodeUnit codeUnit, Pattern pattern) {
        List<String> matches = new ArrayList<>();
        for(Object item: CodeUtil.collectClasses(codeUnit, true, true, pattern)) {
            if(item instanceof ICodeClass) {
                matches.add(String.valueOf(((ICodeClass)item).getAddress()));
            }
        }
        return matches;
    }

    private static void validateInput(Path inputApk) throws ValidationException {
        if(inputApk == null) {
            throw new ValidationException("Missing APK input path");
        }
        Path normalized = inputApk.toAbsolutePath().normalize();
        if(!Files.exists(normalized)) {
            throw new ValidationException("Input file does not exist: " + normalized);
        }
        if(Files.isDirectory(normalized)) {
            throw new ValidationException("Input path is a directory: " + normalized);
        }
        if(!normalized.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".apk")) {
            throw new ValidationException("Only APK input is supported: " + normalized);
        }
    }

    private static int runConfigCommand(CliOptions options, Path configPath, Path baseDir) throws IOException, UsageException {
        Properties config = loadConfig(configPath);
        switch(options.configCommand) {
        case "get":
            requireConfigKey(options);
            String value = config.getProperty(options.configKey);
            if(value == null) {
                return EXIT_VALIDATION;
            }
            System.out.println(value);
            return EXIT_OK;
        case "set":
            requireConfigKey(options);
            if(options.configValue == null || options.configValue.isBlank()) {
                throw new UsageException("Missing config value");
            }
            String configValue = options.configValue;
            if(CONFIG_JEB_HOME.equals(options.configKey)) {
                configValue = resolveAgainst(baseDir, Path.of(configValue)).toAbsolutePath().normalize().toString();
            }
            config.setProperty(options.configKey, configValue);
            saveConfig(configPath, config);
            System.out.printf("Set %s=%s%n", options.configKey, configValue);
            return EXIT_OK;
        case "unset":
            requireConfigKey(options);
            config.remove(options.configKey);
            saveConfig(configPath, config);
            System.out.printf("Unset %s%n", options.configKey);
            return EXIT_OK;
        case "list":
            if(config.isEmpty()) {
                return EXIT_OK;
            }
            List<String> keys = new ArrayList<>();
            for(Object key: config.keySet()) {
                keys.add(String.valueOf(key));
            }
            Collections.sort(keys);
            for(String key: keys) {
                System.out.printf("%s=%s%n", key, config.getProperty(key));
            }
            return EXIT_OK;
        default:
            throw new UsageException("Unknown config command: " + options.configCommand);
        }
    }

    private static void requireConfigKey(CliOptions options) throws UsageException {
        if(options.configKey == null || options.configKey.isBlank()) {
            throw new UsageException("Missing config key");
        }
        if(!CONFIG_JEB_HOME.equals(options.configKey)) {
            throw new UsageException("Unsupported config key: " + options.configKey);
        }
    }

    private static Path resolveJebHome(Path explicit, Path configPath, Path baseDir) throws ValidationException {
        List<Path> candidates = new ArrayList<>();
        if(explicit != null) {
            candidates.add(explicit);
        }
        String env = System.getenv("JEB_HOME");
        if(env != null && !env.isBlank()) {
            candidates.add(Path.of(env));
        }
        String configured = loadConfigQuietly(configPath).getProperty(CONFIG_JEB_HOME);
        if(configured != null && !configured.isBlank()) {
            candidates.add(Path.of(configured));
        }
        candidates.add(baseDir);

        for(Path candidate: candidates) {
            Path normalized = candidate.toAbsolutePath().normalize();
            Path resolvedHome = normalizeJebHomeCandidate(normalized);
            if(resolvedHome != null) {
                return resolvedHome;
            }
        }

        throw new ValidationException("Could not find JEB home. Use --jeb-home, set JEB_HOME, set config key jeb.home, or run from a JEB directory; expected bin/app/jeb.jar or app/jeb.jar.");
    }

    private static Path normalizeJebHomeCandidate(Path candidate) {
        if(Files.isRegularFile(candidate.resolve("bin").resolve("app").resolve("jeb.jar"))) {
            return candidate;
        }
        if(Files.isRegularFile(candidate.resolve("app").resolve("jeb.jar"))) {
            Path parent = candidate.getParent();
            return parent == null ? candidate : parent;
        }
        return null;
    }
    private static Properties loadConfigQuietly(Path configPath) {
        try {
            return loadConfig(configPath);
        }
        catch(IOException e) {
            return new Properties();
        }
    }

    private static Properties loadConfig(Path configPath) throws IOException {
        Properties config = new Properties();
        if(Files.isRegularFile(configPath)) {
            try(InputStream in = Files.newInputStream(configPath)) {
                config.load(in);
            }
        }
        return config;
    }

    private static void saveConfig(Path configPath, Properties config) throws IOException {
        if(configPath.getParent() != null) {
            Files.createDirectories(configPath.getParent());
        }
        try(OutputStream out = Files.newOutputStream(configPath)) {
            config.store(out, "jebcli configuration");
        }
    }

    private static String readLicenseKey(Path jebHome) throws JebInitException {
        Path cfg = jebHome.resolve("bin").resolve("jeb-client.cfg");
        try {
            for(String line: Files.readAllLines(cfg, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if(trimmed.startsWith(".LicenseKey")) {
                    int eq = trimmed.indexOf('=');
                    if(eq >= 0) {
                        String value = trimmed.substring(eq + 1).trim();
                        if(!value.isEmpty()) {
                            return value;
                        }
                    }
                }
            }
        }
        catch(IOException e) {
            throw new JebInitException("Could not read JEB license config: " + cfg);
        }
        throw new JebInitException("No .LicenseKey entry found in " + cfg);
    }

    private static IDataProvider createDataProvider(Path outputRoot) throws JebInitException {
        try {
            Path dbRoot = outputRoot.resolve("jeb-projects");
            Files.createDirectories(dbRoot);
            IFileStore filestore = new SimpleFSFileStore(dbRoot.toString());
            IFileDatabase projectdb = new JDB2Manager(dbRoot.toString());
            BaseConfiguration cfg = new BaseConfiguration();
            IConfiguration config = new CommonsConfigurationWrapper(cfg);
            return new DataProvider(null, projectdb, filestore, null, null, config);
        }
        catch(Exception e) {
            throw new JebInitException("Could not create JEB data provider: " + e.getMessage());
        }
    }

    private static ExportStageResult exportResources(Path apk, Path resourcesDir, RunMetadata metadata) throws IOException {
        ExportStageResult result = new ExportStageResult();
        Set<Path> exportedTargets = new HashSet<>();
        try(ZipFile zip = new ZipFile(apk.toFile())) {
            var entries = zip.entries();
            while(entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if(entry.isDirectory() || isDexEntry(entry.getName())) {
                    continue;
                }

                Path target = resourcesDir.resolve(entry.getName().replace('\\', '/')).normalize();
                if(!target.startsWith(resourcesDir)) {
                    metadata.addError("resources", "Unsafe APK entry path rejected: " + entry.getName());
                    result.success = false;
                    continue;
                }

                Files.createDirectories(target.getParent());
                try(InputStream in = zip.getInputStream(entry); OutputStream out = Files.newOutputStream(target)) {
                    in.transferTo(out);
                }
                exportedTargets.add(target);
            }
        }
        result.fileCount = exportedTargets.size();
        return result;
    }

    private static ExportStageResult exportSmali(IDexUnit dexUnit, Path smaliDir, RunMetadata metadata) throws IOException {
        ExportStageResult result = new ExportStageResult();
        String disassembly = dexUnit.getDisassembly();
        if(disassembly == null || disassembly.isBlank()) {
            metadata.addError("smali", "No disassembly text available for unit " + dexUnit.getName());
            result.success = false;
            return result;
        }

        Path out = smaliDir.resolve(sanitize(UnitUtil.buildFullyQualifiedUnitPath(dexUnit, true, "_")) + ".smali");
        Files.createDirectories(out.getParent());
        Files.writeString(out, disassembly, StandardCharsets.UTF_8);
        result.fileCount = 1;
        return result;
    }

    private static boolean isDexEntry(String entryName) {
        String normalized = entryName.replace('\\', '/').toLowerCase(Locale.ROOT);
        int slash = normalized.lastIndexOf('/');
        String fileName = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        return fileName.endsWith(".dex");
    }

    private static Path resolveAgainst(Path baseDir, Path path) {
        if(path == null || path.isAbsolute()) {
            return path;
        }
        return baseDir.resolve(path).normalize();
    }

    private static String sanitize(String value) {
        return value.replace(' ', '-').replace('\\', '_').replace('/', '_').replace(':', '_');
    }

    private static void writeMetadataQuietly(RunMetadata metadata) {
        if(metadata.outputDir == null) {
            return;
        }
        try {
            Path outputRoot = Path.of(metadata.outputDir);
            Files.createDirectories(outputRoot);
            writeMetadata(outputRoot.resolve("metadata.json"), metadata);
        }
        catch(Exception ignored) {
            // Best effort only after a failed run.
        }
    }

    private static void writeMetadata(Path path, RunMetadata metadata) throws IOException {
        try(FileWriter writer = new FileWriter(path.toFile(), StandardCharsets.UTF_8)) {
            writer.write(metadata.toJson());
        }
    }

    private static void printUsage() {
        System.out.println("""
                Usage:
                  java -jar dist\\jebcli.jar --apk <file.apk> --out <output-dir> [--jeb-home <path>]
                  java -jar dist\\jebcli.jar <file.apk> <output-dir> [--jeb-home <path>]
                  java -jar dist\\jebcli.jar config get jeb.home
                  java -jar dist\\jebcli.jar config set jeb.home <path>
                  java -jar dist\\jebcli.jar config unset jeb.home
                  java -jar dist\\jebcli.jar config list

                Options:
                  --apk <path>       APK file to analyze and decompile
                  --out <path>       Output directory
                  --jeb-home <path>  JEB installation directory containing bin/app/jeb.jar or a bin directory containing app/jeb.jar
                  --config <path>    Config file path; default is jebcli.properties in the caller directory
                  --class <glob>     Decompile only classes matching the glob; repeat to add more filters.
                                     '.' or '/' separate packages, '*' matches any characters. Filters restrict
                                     decompiled/ output only; smali/ and resources/ stay complete.
                                     Examples: --class 'com.example.*' --class com.example.Foo --class '*Activity'
                  --verbose          Print all exporter progress logs without throttling
                  -h, --help         Show this help
                """);
    }

    private static String stackTrace(Throwable throwable) {
        StringBuilder sb = new StringBuilder(throwable.toString());
        for(StackTraceElement element: throwable.getStackTrace()) {
            sb.append("\n  at ").append(element);
        }
        Throwable cause = throwable.getCause();
        if(cause != null) {
            sb.append("\nCaused by: ").append(stackTrace(cause));
        }
        return sb.toString();
    }

    private static final class CliOptions {
        Path inputApk;
        Path outputDir;
        Path jebHome;
        Path cwd;
        Path configPath;
        String configCommand;
        String configKey;
        String configValue;
        List<String> classFilters = new ArrayList<>();
        boolean help;
        boolean verbose;

        static CliOptions parse(String[] args) throws UsageException {
            CliOptions options = new CliOptions();
            List<String> positionals = new ArrayList<>();
            for(int i = 0; i < args.length; i++) {
                String arg = args[i];
                switch(arg) {
                case "config":
                    if(i + 1 >= args.length) {
                        throw new UsageException("Missing config command");
                    }
                    options.configCommand = args[++i];
                    if(i + 1 < args.length) {
                        options.configKey = args[++i];
                    }
                    if(i + 1 < args.length) {
                        options.configValue = args[++i];
                    }
                    if(i + 1 < args.length) {
                        throw new UsageException("Too many config arguments");
                    }
                    break;
                case "-h":
                case "--help":
                    options.help = true;
                    break;
                case "--apk":
                    options.inputApk = Path.of(requireValue(args, ++i, arg));
                    break;
                case "--out":
                    options.outputDir = Path.of(requireValue(args, ++i, arg));
                    break;
                case "--jeb-home":
                    options.jebHome = Path.of(requireValue(args, ++i, arg));
                    break;
                case "--cwd":
                    options.cwd = Path.of(requireValue(args, ++i, arg));
                    break;
                case "--config":
                    options.configPath = Path.of(requireValue(args, ++i, arg));
                    break;
                case "--class":
                    options.classFilters.add(requireValue(args, ++i, arg));
                    break;
                case "--verbose":
                    options.verbose = true;
                    break;
                default:
                    if(arg.startsWith("-")) {
                        throw new UsageException("Unknown option: " + arg);
                    }
                    positionals.add(arg);
                    break;
                }
            }

            if(options.help) {
                return options;
            }
            if(options.configCommand != null) {
                return options;
            }
            if(!positionals.isEmpty()) {
                if(options.inputApk == null && positionals.size() >= 1) {
                    options.inputApk = Path.of(positionals.get(0));
                }
                if(options.outputDir == null && positionals.size() >= 2) {
                    options.outputDir = Path.of(positionals.get(1));
                }
                if(positionals.size() > 2) {
                    throw new UsageException("Too many positional arguments");
                }
            }
            if(options.inputApk == null) {
                throw new UsageException("Missing --apk argument");
            }
            if(options.outputDir == null) {
                throw new UsageException("Missing --out argument");
            }
            return options;
        }

        private static String requireValue(String[] args, int index, String option) throws UsageException {
            if(index >= args.length || args[index].startsWith("-")) {
                throw new UsageException("Missing value for " + option);
            }
            return args[index];
        }
    }

    private static final class DecompileResult {
        boolean success;
        int dexUnits;
        int generatedFiles;
        int resourceFiles;
        int smaliFiles;
    }

    private static final class ExportStageResult {
        boolean success = true;
        int fileCount;
    }

    private static final class RunMetadata {
        final Instant startedAt;
        Instant finishedAt;
        String status = "running";
        String inputApk;
        String outputDir;
        String jebHome;
        int dexUnits;
        int generatedFiles;
        int resourceFiles;
        int smaliFiles;
        final Map<String, List<String>> errors = new TreeMap<>();

        RunMetadata(Instant startedAt) {
            this.startedAt = startedAt;
        }

        void addError(String stage, String message) {
            errors.computeIfAbsent(stage, unused -> new ArrayList<>()).add(message);
        }

        String toJson() {
            StringBuilder sb = new StringBuilder();
            sb.append("{\n");
            appendJsonField(sb, "status", status, true);
            appendJsonField(sb, "startedAt", startedAt.toString(), true);
            appendJsonField(sb, "finishedAt", finishedAt == null ? null : finishedAt.toString(), true);
            appendJsonField(sb, "inputApk", inputApk, true);
            appendJsonField(sb, "outputDir", outputDir, true);
            appendJsonField(sb, "jebHome", jebHome, true);
            sb.append("  \"dexUnits\": ").append(dexUnits).append(",\n");
            sb.append("  \"generatedFiles\": ").append(generatedFiles).append(",\n");
            sb.append("  \"resourceFiles\": ").append(resourceFiles).append(",\n");
            sb.append("  \"smaliFiles\": ").append(smaliFiles).append(",\n");
            sb.append("  \"errors\": {");
            if(!errors.isEmpty()) {
                sb.append('\n');
                int stageIndex = 0;
                for(Map.Entry<String, List<String>> entry: errors.entrySet()) {
                    sb.append("    \"").append(escapeJson(entry.getKey())).append("\": [");
                    for(int i = 0; i < entry.getValue().size(); i++) {
                        if(i > 0) {
                            sb.append(", ");
                        }
                        sb.append("\"").append(escapeJson(entry.getValue().get(i))).append("\"");
                    }
                    sb.append("]");
                    if(++stageIndex < errors.size()) {
                        sb.append(',');
                    }
                    sb.append('\n');
                }
                sb.append("  ");
            }
            sb.append("}\n");
            sb.append("}\n");
            return sb.toString();
        }

        private static void appendJsonField(StringBuilder sb, String name, String value, boolean comma) {
            sb.append("  \"").append(name).append("\": ");
            if(value == null) {
                sb.append("null");
            }
            else {
                sb.append("\"").append(escapeJson(value)).append("\"");
            }
            if(comma) {
                sb.append(',');
            }
            sb.append('\n');
        }

        private static String escapeJson(String value) {
            return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\r", "\\r").replace("\n", "\\n");
        }
    }

    private static final class UsageException extends Exception {
        UsageException(String message) {
            super(message);
        }
    }

    private static final class ValidationException extends Exception {
        ValidationException(String message) {
            super(message);
        }
    }

    private static final class JebInitException extends Exception {
        JebInitException(String message) {
            super(message);
        }

        JebInitException(Throwable cause) {
            super(cause.getMessage(), cause);
        }
    }

    private static final class AnalysisException extends Exception {
        AnalysisException(String message) {
            super(message);
        }

        AnalysisException(Throwable cause) {
            super(cause.getMessage(), cause);
        }
    }

    private static final class ExportException extends Exception {
        ExportException(Throwable cause) {
            super(cause.getMessage(), cause);
        }
    }
}


















