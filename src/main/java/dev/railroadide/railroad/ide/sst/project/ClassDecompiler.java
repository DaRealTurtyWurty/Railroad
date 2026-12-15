package dev.railroadide.railroad.ide.sst.project;

import org.jetbrains.java.decompiler.api.Decompiler;
import org.jetbrains.java.decompiler.main.extern.IContextSource;
import org.jetbrains.java.decompiler.main.extern.IFernflowerLogger;
import org.jetbrains.java.decompiler.main.extern.IFernflowerPreferences;
import org.jetbrains.java.decompiler.main.extern.IResultSaver;
import org.jspecify.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Turns single classes from a project's classpath back into Java source.
 */
public final class ClassDecompiler implements AutoCloseable {
    private final List<ZipFile> archives = new ArrayList<>();
    private final List<Path> paths = new ArrayList<>();

    /**
     * Opens the archives that classes are read from.
     *
     * @param classpath classpath jars; folders and missing files are skipped
     * @throws IOException if an archive cannot be opened
     */
    public ClassDecompiler(List<Path> classpath) throws IOException {
        try {
            for (Path archive : classpath) {
                if (Files.isRegularFile(archive) && archive.toString().endsWith(".jar")) {
                    archives.add(new ZipFile(archive.toFile()));
                    paths.add(archive);
                }
            }
        } catch (IOException exception) {
            close();
            throw exception;
        }
    }

    /**
     * Finds the archive that holds a class.
     *
     * @param binaryName name such as {@code net.example.Thing}
     * @return classpath entry, or empty when no archive holds the class
     */
    public Optional<Path> archive(String binaryName) {
        String entry = binaryName.replace('.', '/') + ".class";
        for (int index = 0; index < archives.size(); index++) {
            if (archives.get(index).getEntry(entry) != null)
                return Optional.of(paths.get(index));
        }

        return Optional.empty();
    }

    /**
     * Decompiles a top-level class together with its nested classes.
     *
     * @param binaryName name such as {@code net.example.Thing}
     * @return Java source, or empty when no archive holds the class or it cannot be decompiled
     */
    public Optional<String> decompile(String binaryName) {
        String path = binaryName.replace('.', '/');
        ZipFile archive = archives.stream().filter(candidate -> candidate.getEntry(path + ".class") != null)
            .findFirst().orElse(null);
        if (archive == null)
            return Optional.empty();

        List<IContextSource.Entry> classes = archive.stream().map(ZipEntry::getName)
            .filter(name -> name.endsWith(".class") && name.startsWith(path))
            .map(name -> name.substring(0, name.length() - ".class".length()))
            .filter(name -> name.equals(path) || name.charAt(path.length()) == '$')
            .map(IContextSource.Entry::atBase).toList();
        var output = new Output(path);
        Decompiler.builder().inputs(new Classes(classes, output)).libraries(new Classes(List.of(), output))
            .logger(IFernflowerLogger.NO_OP)
            .option(IFernflowerPreferences.INCLUDE_JAVA_RUNTIME, "")
            .option(IFernflowerPreferences.INCLUDE_ENTIRE_CLASSPATH, "0")
            .option(IFernflowerPreferences.THREADS, "1")
            .option(IFernflowerPreferences.BANNER, "")
            .option(IFernflowerPreferences.LITERALS_AS_IS, "1")
            .output(output).build().decompile();
        return Optional.ofNullable(output.source);
    }

    private byte @Nullable [] classBytes(String path) throws IOException {
        String file = path + ".class";
        for (ZipFile archive : archives) {
            ZipEntry entry = archive.getEntry(file);
            if (entry != null) {
                try (InputStream input = archive.getInputStream(entry)) {
                    return input.readAllBytes();
                }
            }
        }

        if (!path.startsWith("java/"))
            return null;

        try (InputStream input = ClassLoader.getSystemResourceAsStream(file)) {
            return input == null ? null : input.readAllBytes();
        }
    }

    @Override
    public void close() throws IOException {
        IOException failure = null;
        for (ZipFile archive : archives) {
            try {
                archive.close();
            } catch (IOException exception) {
                failure = exception;
            }
        }

        if (failure != null)
            throw failure;
    }

    private final class Classes implements IContextSource {
        private final List<Entry> classes;
        private final Output output;

        private Classes(List<Entry> classes, Output output) {
            this.classes = classes;
            this.output = output;
        }

        @Override
        public String getName() {
            return "classpath";
        }

        @Override
        public Entries getEntries() {
            return new Entries(classes, List.of(), List.of());
        }

        @Override
        public boolean isLazy() {
            return classes.isEmpty();
        }

        @Override
        public boolean hasClass(String className) throws IOException {
            return classBytes(className) != null;
        }

        @Override
        public byte[] getClassBytes(String className) throws IOException {
            return classBytes(className);
        }

        @Override
        public @Nullable InputStream getInputStream(String resource) throws IOException {
            byte[] bytes = resource.endsWith(".class")
                ? classBytes(resource.substring(0, resource.length() - ".class".length()))
                : null;
            return bytes == null ? null : new ByteArrayInputStream(bytes);
        }

        @Override
        public IOutputSink createOutputSink(IResultSaver saver) {
            return output;
        }
    }

    /**
     * Keeps the source of one class. Nothing is written to disk.
     */
    private static final class Output implements IContextSource.IOutputSink, IResultSaver {
        private final String path;
        private @Nullable String source;

        private Output(String path) {
            this.path = path;
        }

        @Override
        public void begin() {
        }

        @Override
        public void acceptClass(String qualifiedName, String fileName, String content, int[] mapping) {
            if (qualifiedName.equals(path)) {
                source = content;
            }
        }

        @Override
        public void acceptDirectory(String directory) {
        }

        @Override
        public void acceptOther(String name) {
        }

        @Override
        public void saveFolder(String name) {
        }

        @Override
        public void copyFile(String source, String name, String entry) {
        }

        @Override
        public void saveClassFile(String name, String className, String entry, String content, int[] mapping) {
        }

        @Override
        public void createArchive(String name, String archive, Manifest manifest) {
        }

        @Override
        public void saveDirEntry(String name, String archive, String entry) {
        }

        @Override
        public void copyEntry(String source, String name, String archive, String entry) {
        }

        @Override
        public void saveClassEntry(String name, String archive, String className, String entry, String content) {
        }

        @Override
        public void closeArchive(String name, String archive) {
        }

        @Override
        public void close() {
        }
    }
}
