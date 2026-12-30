// Prints what the web UI shows for a repository or a component, from the code of the web UI itself.
// Runs in the image of Node, with app/megarepo-web-ui/frontend/src in /src.
import { registerHooks } from 'node:module';

// The sources leave out the extension, which Vite does not mind and Node does.
registerHooks({
  resolve: (specifier, context, next) =>
    next(/^\.\.?\//.test(specifier) && !/\.\w+$/.test(specifier) ? `${specifier}.ts` : specifier, context),
});
const { installGuides, publishGuides, componentGuides } = await import('/src/lib/clientSetup.ts');
const { repository, group, component, asset } = await import('/src/test/fixtures.ts');

const { kind, repo, coordinates, assets, context } = JSON.parse(process.argv[2]);
const target =
  repo.type === 'group' ? group(repo.name, repo.format, repo.members) : repository(repo.name, repo.format, repo.type);
const guides = {
  install: () => installGuides(target, context),
  publish: () => publishGuides(target, context),
  component: () =>
    componentGuides(component(repo.format, coordinates, (assets ?? []).map((path) => asset(path))), target, context),
};
console.log(JSON.stringify(guides[kind]()));
