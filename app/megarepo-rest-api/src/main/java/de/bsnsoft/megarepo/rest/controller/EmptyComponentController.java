package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.repository.EmptyComponents;
import de.bsnsoft.megarepo.repository.EmptyComponents.Found;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Entries of the component list that have no file any more, left behind by versions before 0.12.0. */
@RestController
@RequestMapping("/api/v1/admin/empty-components")
public class EmptyComponentController {

    private static final Logger log = LoggerFactory.getLogger(EmptyComponentController.class);

    private static final int EXAMPLES = 100;

    private final EmptyComponents emptyComponents;

    public EmptyComponentController(EmptyComponents emptyComponents) {
        this.emptyComponents = emptyComponents;
    }

    public record Deleted(long deleted) {}

    @GetMapping
    public Found find() {
        return emptyComponents.find(EXAMPLES);
    }

    @DeleteMapping
    public Deleted delete() {
        long deleted = emptyComponents.delete();
        log.info("Deleted {} components without files", deleted);
        return new Deleted(deleted);
    }
}
