package de.bsnsoft.megarepo.storage.file;

import de.bsnsoft.megarepo.core.storage.BlobStoreVisitor;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Sorts the files below the content directory by what they are, see {@link FileBlobStore}. */
class ContentWalk extends SimpleFileVisitor<Path> {

    private static final Pattern VOLUME = Pattern.compile("vol-\\d{2,3}");
    private static final Pattern CHAPTER = Pattern.compile("chap-\\d{3}");
    private static final Pattern UUID =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private record Found(Path file, long size, Instant writtenAt) {}

    private final Path contentDir;
    private final BlobStoreVisitor visitor;

    /** Of the directory that is being visited, by uuid. */
    private final Set<String> blobs = new HashSet<>();
    private final Map<String, Found> properties = new HashMap<>();

    ContentWalk(Path contentDir, BlobStoreVisitor visitor) {
        this.contentDir = contentDir;
        this.visitor = visitor;
    }

    @Override
    public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
        String fileName = file.getFileName().toString();
        int dot = fileName.indexOf('.');
        String uuid = dot < 0 ? "" : fileName.substring(0, dot);
        if (!attributes.isRegularFile() || !isChapter(file.getParent()) || !UUID.matcher(uuid).matches()) {
            visitor.foreign(nameOf(file), attributes.size());
            return FileVisitResult.CONTINUE;
        }
        Instant writtenAt = attributes.lastModifiedTime().toInstant();
        switch (fileName.substring(dot)) {
            case FileBlobStore.BYTES -> {
                blobs.add(uuid);
                visitor.blob(nameOf(file.resolveSibling(uuid)), attributes.size(), writtenAt);
            }
            case FileBlobStore.PROPERTIES -> properties.put(uuid, new Found(file, attributes.size(), writtenAt));
            case FileBlobStore.TEMPORARY -> remains(new Found(file, attributes.size(), writtenAt));
            default -> visitor.foreign(nameOf(file), attributes.size());
        }
        return FileVisitResult.CONTINUE;
    }

    @Override
    public FileVisitResult postVisitDirectory(Path directory, IOException failure) throws IOException {
        if (failure != null) {
            throw failure;
        }
        // The properties are written before the blob gets its name.
        properties.keySet().removeAll(blobs);
        for (Found lonely : properties.values()) {
            if (!Files.exists(lonely.file().resolveSibling(blobName(lonely.file())))) {
                remains(lonely);
            }
        }
        properties.clear();
        blobs.clear();
        return FileVisitResult.CONTINUE;
    }

    private static String blobName(Path propertiesFile) {
        return propertiesFile.getFileName().toString().replace(FileBlobStore.PROPERTIES, FileBlobStore.BYTES);
    }

    private void remains(Found found) throws IOException {
        if (visitor.remains(nameOf(found.file()), found.size(), found.writtenAt())) {
            Files.deleteIfExists(found.file());
        }
    }

    @Override
    public FileVisitResult visitFileFailed(Path file, IOException failure) throws IOException {
        if (failure instanceof NoSuchFileException && !file.equals(contentDir)) {
            return FileVisitResult.CONTINUE; // deleted since the directory was read
        }
        Path name = contentDir.relativize(file);
        if (!file.equals(contentDir) && !VOLUME.matcher(name.getName(0).toString()).matches()) {
            visitor.foreign(nameOf(file), 0); // "lost+found", for example
            return FileVisitResult.CONTINUE;
        }
        throw failure;
    }

    private boolean isChapter(Path directory) {
        Path name = contentDir.relativize(directory);
        return name.getNameCount() == 2
                && VOLUME.matcher(name.getName(0).toString()).matches()
                && CHAPTER.matcher(name.getName(1).toString()).matches();
    }

    private String nameOf(Path file) {
        return contentDir.relativize(file).toString();
    }
}
