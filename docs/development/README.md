# Development guides

Start with the [development environment](../development.md) to configure the toolchains, database and local application. The guides below explain how to implement, validate, deploy and review changes; the [architecture documentation](../architecture/README.md) explains the underlying system contracts.

## Build and validate

- [Backend testing](tests.md): Test fixtures, Maven commands, PostgreSQL suites, CI and diagnostics.
- [Frontend development](frontend.md): Frontend conventions, API integration, component tests and authorization diagnostics.
- [Production-style Compose acceptance](production-compose.md): Entry point to the deployment and persistence runbooks for local smoke and deployed tests.
- [Modulith performance benchmark](benchmark.md): Disposable public-ingress Finance workload, named scenarios and local reports.
- [Deployment guide](../../deploy/README.md): Image builds, local Compose setup and runtime checks.
- [Host operator runbook](../../deploy/host/README.md): Existing production-host provisioning, releases and recovery.

## Contribute and review

- [AI-assisted development and quality assurance](ai-development-workflow.md): Task specifications, plans, review gates, acceptance and autonomous implementation extension.
- [ChatGPT workspace and review workflow](chatgpt-development-workflow.md): Practical offline handoff, patches and GitHub review workflow.
- [Workflow illustrations](assets/): Screenshots used by the ChatGPT development guide.
- [Repository agent guidance](../../AGENTS.md): Repository conventions and applicable engineering and documentation skills.

Back to [documentation index](../README.md).
