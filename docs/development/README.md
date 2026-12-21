# Development guides

Start with the [development environment](../development.md) to configure the toolchains, database and local application. The guides below explain how to implement, validate, deploy and review changes; the [architecture documentation](../architecture/README.md) explains the underlying system contracts.

## Build and validate

- [Backend testing](tests.md): Test fixtures, Maven commands, PostgreSQL suites, CI and diagnostics.
- [Frontend development](frontend.md): Frontend conventions, API integration, component tests and authorization diagnostics.
- [Local k3d deployment](../../deploy/README.md#local-k3d-cluster): Developer cluster, smoke, benchmark, browser access and diagnosis.
- [Modulith performance benchmark](benchmark.md): Disposable public-ingress Finance workload, named scenarios and local reports.
- [University Compose stack](production-compose.md): Pointer to the host Compose topology still used on the course VM.
- [Host operator runbook](../../deploy/host/README.md): University-host provisioning, releases and recovery.

## Contribute and review

- [AI-assisted development and quality assurance](ai-development-workflow.md): Task specifications, plans, review gates, acceptance and autonomous implementation extension.
- [ChatGPT workspace and review workflow](chatgpt-development-workflow.md): Practical offline handoff, patches and GitHub review workflow.
- [Workflow illustrations](assets/): Screenshots used by the ChatGPT development guide.
- [Repository agent guidance](../../AGENTS.md): Repository conventions and applicable engineering and documentation skills.

Back to [documentation index](../README.md).
