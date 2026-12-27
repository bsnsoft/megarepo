package de.bsnsoft.megarepo.core.storage;

/** A blob that has just been written, with the size and the checksums found on the way. */
public record StoredBlob(BlobRef ref, BlobProperties properties) {
}
