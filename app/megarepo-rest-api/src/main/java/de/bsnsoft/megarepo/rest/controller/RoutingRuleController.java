package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.core.exception.ConflictException;
import de.bsnsoft.megarepo.core.exception.NotFoundException;
import de.bsnsoft.megarepo.core.exception.ValidationException;
import de.bsnsoft.megarepo.database.entity.RoutingRuleEntity;
import de.bsnsoft.megarepo.database.repository.RoutingRuleJpaRepository;
import de.bsnsoft.megarepo.repository.routing.RoutingRules;
import de.bsnsoft.megarepo.rest.dto.routing.CreateRoutingRuleRequest;
import de.bsnsoft.megarepo.rest.dto.routing.RoutingRuleXO;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/routing-rules")
public class RoutingRuleController {

    private final RoutingRuleJpaRepository routingRuleRepository;
    private final RoutingRules routingRules;

    public RoutingRuleController(RoutingRuleJpaRepository routingRuleRepository, RoutingRules routingRules) {
        this.routingRuleRepository = routingRuleRepository;
        this.routingRules = routingRules;
    }

    @GetMapping
    public ResponseEntity<List<RoutingRuleXO>> list() {
        var usage = routingRules.usage();
        var rules = routingRuleRepository.findAll().stream().map(rule -> toXO(rule, usage)).toList();
        return ResponseEntity.ok(rules);
    }

    @GetMapping("/{name}")
    public ResponseEntity<RoutingRuleXO> get(@PathVariable String name) {
        var entity = routingRuleRepository
                .findById(name)
                .orElseThrow(() -> new NotFoundException("Routing rule not found: " + name));
        return ResponseEntity.ok(toXO(entity, routingRules.usage()));
    }

    @PostMapping
    public ResponseEntity<RoutingRuleXO> create(@Valid @RequestBody CreateRoutingRuleRequest request) {
        if (routingRuleRepository.existsById(request.name())) {
            throw new ValidationException("Routing rule already exists: " + request.name());
        }
        validate(request);

        var entity = new RoutingRuleEntity();
        entity.setName(request.name());
        entity.setDescription(request.description());
        entity.setMode(request.mode());
        entity.setMatchers(Map.of("patterns", request.matchers()));
        entity.setCreatedAt(Instant.now());

        var saved = routingRuleRepository.save(entity);
        routingRules.refresh();
        return ResponseEntity.created(URI.create("/api/v1/routing-rules/" + saved.getName()))
                .body(toXO(saved, Map.of()));
    }

    @PutMapping("/{name}")
    public ResponseEntity<RoutingRuleXO> update(
            @PathVariable String name, @Valid @RequestBody CreateRoutingRuleRequest request) {
        var entity = routingRuleRepository
                .findById(name)
                .orElseThrow(() -> new NotFoundException("Routing rule not found: " + name));
        validate(request);

        entity.setDescription(request.description());
        entity.setMode(request.mode());
        entity.setMatchers(Map.of("patterns", request.matchers()));

        var saved = routingRuleRepository.save(entity);
        routingRules.refresh();
        return ResponseEntity.ok(toXO(saved, routingRules.usage()));
    }

    @DeleteMapping("/{name}")
    public ResponseEntity<Void> delete(@PathVariable String name) {
        if (!routingRuleRepository.existsById(name)) {
            throw new NotFoundException("Routing rule not found: " + name);
        }
        var users = routingRules.usage().getOrDefault(name, List.of());
        if (!users.isEmpty()) {
            throw new ConflictException("Routing rule '%s' is used by %s. Take it out of their settings first"
                    .formatted(name, String.join(", ", users)));
        }
        routingRuleRepository.deleteById(name);
        routingRules.refresh();
        return ResponseEntity.noContent().build();
    }

    private static RoutingRuleXO toXO(RoutingRuleEntity entity, Map<String, List<String>> usage) {
        return new RoutingRuleXO(
                entity.getName(), entity.getDescription(), entity.getMode(), RoutingRules.patternsOf(entity),
                entity.getCreatedAt(), usage.getOrDefault(entity.getName(), List.of()));
    }

    private static void validate(CreateRoutingRuleRequest request) {
        String mode = request.mode();
        if (!"ALLOW".equals(mode) && !"BLOCK".equals(mode)) {
            throw new ValidationException("Mode must be either ALLOW or BLOCK, got: " + mode);
        }
        RoutingRules.validatePatterns(request.matchers());
    }
}
