# Local production-style Compose acceptance

The production-image/Compose workflow, Docker-outside-of-Docker setup, database initialization, secret and TLS handling, smoke-test commands, and recovery instructions are maintained in the [deployment README](../../deploy/README.md). The production host runs the same stack; its preparation, deployments, rollbacks and backups are described in the [host operator runbook](../../deploy/host/README.md).

For the persistence and permission model used by the acceptance test, see [persistence architecture](../architecture/persistence.md). For the task requirements and recorded acceptance evidence, see the [P2.6 implementation plan](../internal/tasks/p2.6-production-packaging/plan.md).
