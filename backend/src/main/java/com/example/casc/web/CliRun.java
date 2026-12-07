package com.example.casc.web;

import com.example.casc.cli.Cli;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Runs one command of the command line in-process, in a private temporary folder that is deleted afterwards.
 * The web pages use it so that every web feature behaves exactly like its command: same code, same findings, same exit code.
 * The pages build the argument list themselves from fixed option names; a user value never becomes an option name
 * (values that start with a dash are refused by {@link #value(String)}).
 */
final class CliRun implements AutoCloseable {
    record Result(int exit, String out, String err) {}

    private final Path dir;

    private CliRun(Path dir) {
        this.dir = dir;
    }

    static CliRun create() throws IOException {
        return new CliRun(Files.createTempDirectory("casc-web-"));
    }

    /** A user-supplied option value: it must not look like an option. */
    static String value(String v) {
        String t = v == null ? "" : v.trim();
        if (t.startsWith("-")) {
            throw new IllegalArgumentException("A value cannot start with a dash: " + t);
        }
        return t;
    }

    Path resolve(String name) {
        Path p = dir.resolve(name).normalize();
        if (!p.startsWith(dir)) {
            throw new IllegalArgumentException("Invalid file name.");
        }
        return p;
    }

    /** Writes a text file in the work folder and returns its path (for use as an option value). */
    String write(String name, String content) throws IOException {
        Path p = resolve(name);
        Path parent = p.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(p, content, StandardCharsets.UTF_8);
        return p.toString();
    }

    String path(String name) {
        return resolve(name).toString();
    }

    boolean exists(String name) {
        return Files.isRegularFile(resolve(name));
    }

    byte[] read(String name) throws IOException {
        return Files.readAllBytes(resolve(name));
    }

    /** The regular files directly inside a sub folder of the work folder, sorted by name. */
    List<String> files(String sub) throws IOException {
        Path d = resolve(sub);
        if (!Files.isDirectory(d)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(d)) {
            List<String> out = new ArrayList<>();
            s.filter(Files::isRegularFile).forEach(p -> out.add(p.getFileName().toString()));
            out.sort(Comparator.naturalOrder());
            return out;
        }
    }

    Result run(List<String> args) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        ByteArrayOutputStream e = new ByteArrayOutputStream();
        int code;
        try (PrintStream po = new PrintStream(o, true, StandardCharsets.UTF_8); PrintStream pe = new PrintStream(e, true, StandardCharsets.UTF_8)) {
            code = Cli.run(args.toArray(new String[0]), new ByteArrayInputStream(new byte[0]), po, pe,
                    k -> k.equals("CASC_INPUT_ROOT") ? dir.toString() : null);
        }
        return new Result(code, scrub(o.toString(StandardCharsets.UTF_8)), scrub(e.toString(StandardCharsets.UTF_8)));
    }

    /** Messages mention files in the temporary folder; show them without its location. */
    private String scrub(String s) {
        return s.replace(dir.toString() + File.separator, "").replace(dir.toString(), "(work folder)");
    }

    @Override
    public void close() throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }
}
