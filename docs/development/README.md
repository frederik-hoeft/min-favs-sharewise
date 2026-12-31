# Development guides

Start with the [development environment](../development.md) to configure the toolchains, database and local application. The guides below explain how to implement, validate, deploy and review changes; the [architecture documentation](../architecture/README.md) explains the underlying system contracts.

## Build and validate

- [Backend testing](tests.md): Test fixtures, Maven commands, PostgreSQL suites, CI and diagnostics.
- [Frontend development](frontend.md): Frontend conventions, API integration, component tests and authorization diagnostics.
- [Deployment topology](../architecture/deployment.md): Shared Kubernetes workload graph, parallel monitoring plane, profiles and GitOps ownership.
- [Local k3d deployment](../../deploy/README.md#local-k3d-cluster): Developer cluster, smoke, benchmark and diagnosis.
- [Browser access](browser-access.md): Chrome, Brave and Firefox on Linux and Windows for local and staging origins, including Grafana with and without Cloudflare.
- [Modulith performance benchmark](benchmark.md): Disposable public-ingress Finance workload, named scenarios, report provenance and teardown.
- [Deployment guide](../../deploy/README.md): Operator commands for local k3d, staging Flux and the deferred native university rollout.

## Contribute and review

- [AI-assisted development and quality assurance](ai-development-workflow.md): Task specifications, plans, review gates, acceptance and autonomous implementation extension.
- [ChatGPT workspace and review workflow](chatgpt-development-workflow.md): Practical offline handoff, patches and GitHub review workflow.
- [Workflow illustrations](assets/): Screenshots used by the ChatGPT development guide.
- [Repository agent guidance](../../AGENTS.md): Repository conventions and applicable engineering and documentation skills.

Back to [documentation index](../README.md).
