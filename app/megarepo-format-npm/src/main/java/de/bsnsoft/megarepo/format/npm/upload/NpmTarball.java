package de.bsnsoft.megarepo.format.npm.upload;

/**
 * What a registry reads from a package tarball.
 *
 * @param packageJson the raw {@code package.json} of the package
 * @param shrinkwrap whether the package ships an {@code npm-shrinkwrap.json}
 * @param bindingGyp whether the package has a {@code binding.gyp}, which npm builds on install
 */
public record NpmTarball(byte[] packageJson, boolean shrinkwrap, boolean bindingGyp) {}
