# Design

How this app is built: its stack, layout and conventions.
Read it with `AGENTS.md`, which has the working rules and how the app is tested.

*Svelte's own documentation is vendored in this repo under `docs/svelte/`: the Svelte part of
the official abridged `llms.txt` (`llms-small.txt`). Consult it when working with Svelte.*

---

## Svelte

The front end is a Svelte 5 single-page application written in TypeScript, under
`src/main/frontend/src`. It uses runes: state is a `$state` value where it is declared, derived
values are `$derived`, and data travels to components by props and between modules by plain
module exports (`*.svelte.ts` for shared reactive state). SvelteKit is not used. Do not use
`setContext`/`getContext`. Pages are components under `pages/`, listed in the route table in
`App.svelte`; the router is `router.svelte.ts`. Follow ordinary Svelte conventions and idioms
throughout. Svelte's documentation is the guidance for the front end:
<https://svelte.dev/docs/svelte>.

## Javalin

The server is a plain Javalin application with JDBC against the in-memory H2 database, and Flyway
migrations under `src/main/resources/db/migration`. There is no dependency-injection framework:
what a handler needs is passed to it or reached through a static, such as `Database` for the
connection pool and `Audit` for the audit file. Endpoints are registered in `Application` with
static handler methods in `*Controller` classes. Follow Javalin's documentation and idioms
throughout: <https://javalin.io/documentation>.
