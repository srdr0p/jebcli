package com.cxv.jebcli;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Properties;

public final class ConfigCli {
    private static final String CONFIG_FILE_NAME = "jebcli.properties";
    private static final String CONFIG_JEB_HOME = "jeb.home";

    public static void main(String[] args) throws Exception {
        int exitCode = new ConfigCli().run(args);
        if(exitCode != 0) {
            System.exit(exitCode);
        }
    }

    private int run(String[] args) throws Exception {
        Path cwd = Path.of("").toAbsolutePath().normalize();
        Path configPath = null;
        List<String> remaining = new ArrayList<>();

        for(int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch(arg) {
            case "--cwd":
                cwd = Path.of(requireValue(args, ++i, arg)).toAbsolutePath().normalize();
                break;
            case "--config":
                configPath = Path.of(requireValue(args, ++i, arg));
                break;
            default:
                remaining.add(arg);
                break;
            }
        }

        if(configPath == null) {
            configPath = cwd.resolve(CONFIG_FILE_NAME);
        }
        if(configPath.getParent() == null) {
            configPath = cwd.resolve(configPath);
        }
        configPath = configPath.toAbsolutePath().normalize();

        if(remaining.isEmpty() || !"config".equals(remaining.get(0))) {
            throw new UsageException("Expected config command");
        }
        if(remaining.size() < 2) {
            throw new UsageException("Missing config command");
        }

        String command = remaining.get(1);
        String key = remaining.size() >= 3 ? remaining.get(2) : null;
        String value = remaining.size() >= 4 ? remaining.get(3) : null;
        if(remaining.size() > 4) {
            throw new UsageException("Too many config arguments");
        }

        Properties config = loadConfig(configPath);
        switch(command) {
        case "get":
            requireKey(key);
            String existing = config.getProperty(key);
            if(existing == null) {
                return 10;
            }
            System.out.println(existing);
            return 0;
        case "set":
            requireKey(key);
            if(value == null || value.isBlank()) {
                throw new UsageException("Missing config value");
            }
            String normalizedValue = value;
            if(CONFIG_JEB_HOME.equals(key)) {
                normalizedValue = resolveAgainst(cwd, Path.of(value)).toAbsolutePath().normalize().toString();
            }
            config.setProperty(key, normalizedValue);
            saveConfig(configPath, config);
            System.out.printf("Set %s=%s%n", key, normalizedValue);
            return 0;
        case "unset":
            requireKey(key);
            config.remove(key);
            saveConfig(configPath, config);
            System.out.printf("Unset %s%n", key);
            return 0;
        case "list":
            List<String> keys = new ArrayList<>();
            for(Object item: config.keySet()) {
                keys.add(String.valueOf(item));
            }
            Collections.sort(keys);
            for(String item: keys) {
                System.out.printf("%s=%s%n", item, config.getProperty(item));
            }
            return 0;
        default:
            throw new UsageException("Unknown config command: " + command);
        }
    }

    private static String requireValue(String[] args, int index, String option) throws UsageException {
        if(index >= args.length) {
            throw new UsageException("Missing value for " + option);
        }
        return args[index];
    }

    private static void requireKey(String key) throws UsageException {
        if(key == null || key.isBlank()) {
            throw new UsageException("Missing config key");
        }
        if(!CONFIG_JEB_HOME.equals(key)) {
            throw new UsageException("Unsupported config key: " + key);
        }
    }

    private static Path resolveAgainst(Path baseDir, Path path) {
        if(path == null || path.isAbsolute()) {
            return path;
        }
        return baseDir.resolve(path).normalize();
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

    private static final class UsageException extends Exception {
        UsageException(String message) {
            super(message);
        }
    }
}
