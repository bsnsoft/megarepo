package de.bsnsoft.megarepo.repository.assets;

import de.bsnsoft.megarepo.core.repository.RepositoryType;
import de.bsnsoft.megarepo.core.storage.BlobContent;
import de.bsnsoft.megarepo.repository.RepositorySizes;
import de.bsnsoft.megarepo.repository.RepositorySizes.Size;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RepositorySizesDatabaseTest extends AssetDatabaseTest {

    @Test
    @DisplayName("counts every repository on its own, and those without files as well")
    void sizes() {
        var other = repository("other", RepositoryType.HOSTED, "ALLOW");
        var empty = repository("empty", RepositoryType.HOSTED, "ALLOW");
        store.store(upload("a", "12345"));
        store.store(upload("b", "123"));
        store.store(new AssetUpload(other, null, null).file("without a component", "text/plain",
                BlobContent.of(new byte[7])));
        var sizes = new RepositorySizes(jdbc);

        var current = sizes.current();

        assertThat(current.of(repo.id())).isEqualTo(new Size(2, 2, 8)).isEqualTo(sizes.of(repo.id()));
        assertThat(current.of(other.id())).isEqualTo(new Size(0, 1, 7)).isEqualTo(sizes.of(other.id()));
        assertThat(current.of(empty.id())).isEqualTo(new Size(0, 0, 0)).isEqualTo(sizes.of(empty.id()));
        assertThat(current.of(UUID.randomUUID())).isEqualTo(new Size(0, 0, 0));
        assertThat(current.of(List.of(repo.id(), other.id()))).isEqualTo(new Size(2, 3, 15)).isEqualTo(current.total());

        store.store(upload("c", "1"));
        assertThat(sizes.current().total()).as("a small installation has no old figures").isEqualTo(new Size(3, 4, 16));
    }
}
