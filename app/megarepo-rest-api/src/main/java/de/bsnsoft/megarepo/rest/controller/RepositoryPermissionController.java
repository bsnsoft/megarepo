package de.bsnsoft.megarepo.rest.controller;

import de.bsnsoft.megarepo.database.entity.RepositoryPermissionSettingsEntity;
import de.bsnsoft.megarepo.rest.dto.security.RepositoryPermissionPreviewXO;
import de.bsnsoft.megarepo.rest.dto.security.RepositoryPermissionPreviewXO.LossXO;
import de.bsnsoft.megarepo.rest.dto.security.RepositoryPermissionSettingsXO;
import de.bsnsoft.megarepo.security.rbac.RepositoryPermissionPreview;
import de.bsnsoft.megarepo.security.rbac.RepositoryPermissionSwitch;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;

/** The switch for permissions per repository, and what turning it on would change. */
@RestController
@RequestMapping("/api/v1/security/repository-permissions")
public class RepositoryPermissionController {

    private final RepositoryPermissionSwitch permissionSwitch;
    private final RepositoryPermissionPreview permissionPreview;

    public RepositoryPermissionController(
            RepositoryPermissionSwitch permissionSwitch, RepositoryPermissionPreview permissionPreview) {
        this.permissionSwitch = permissionSwitch;
        this.permissionPreview = permissionPreview;
    }

    @GetMapping
    public ResponseEntity<RepositoryPermissionSettingsXO> get() {
        return ResponseEntity.ok(toXO(permissionSwitch.settings()));
    }

    @PutMapping
    public ResponseEntity<RepositoryPermissionSettingsXO> update(
            Principal caller, @Valid @RequestBody RepositoryPermissionSettingsXO request) {
        return ResponseEntity.ok(toXO(permissionSwitch.turn(request.enforced(), caller.getName())));
    }

    /** Whoever has used a repository in the last 30 days in a way their roles do not allow. */
    @GetMapping("/preview")
    public ResponseEntity<RepositoryPermissionPreviewXO> preview() {
        var preview = permissionPreview.preview();
        return ResponseEntity.ok(new RepositoryPermissionPreviewXO(
                preview.since(),
                preview.coveredSince(),
                preview.losses().stream()
                        .map(loss -> new LossXO(
                                loss.userId(),
                                loss.guest(),
                                loss.repository(),
                                loss.format(),
                                loss.permission().id(),
                                loss.requests(),
                                loss.lastAt(),
                                loss.certain()))
                        .toList()));
    }

    private static RepositoryPermissionSettingsXO toXO(RepositoryPermissionSettingsEntity settings) {
        return new RepositoryPermissionSettingsXO(
                settings.isEnforced(), settings.getUpdatedAt(), settings.getUpdatedBy());
    }
}
