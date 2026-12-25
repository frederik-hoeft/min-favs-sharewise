# Group Fact CLI Simulator (test-only)

`GroupFactCliSimulator` lives strictly under `src/test/java` so it is never packaged into the production `finance-messaging-gateway` JAR or OCI image (P9.6b D6, INV-6).

## Input format (JSON lines)

Each non-blank line is a JSON object representing one AMQP delivery:

| Field | Required | Notes |
| --- | --- | --- |
| `type` | yes | `groups.group-created.v1`, `groups.member-added.v1` or `groups.member-removed.v1` |
| `messageId` | no | Canonical lowercase UUID matching `body.eventId` |
| `contentType` | no | Defaults to `application/json` |
| `appId` | no | Defaults to `sharewise-groups` |
| `userId` | no | Broker publisher identity (never forwarded over HTTP) |
| `headers` | no | Object of AMQP headers (for example to test `__TypeId__` rejection) |
| `body` | yes | JSON object payload, or a raw string (useful for testing malformed payloads) |

`body.groupId` must be a canonical lowercase RFC 9562 UUIDv7.

See `sample-group-facts.jsonl` for examples of all three event types.

## Flags

```text
--target-url <URI>         Target base URL (modulith or P9.6a internal port)
--input <file>             JSON-lines input file (defaults to stdin)
--concurrency <N>          Parallel replay workers (default 1)
--connect-timeout-ms <ms>  HTTP connect timeout in ms (default 2000)
--read-timeout-ms <ms>     HTTP read timeout in ms (default 10000)
--allow-plaintext          Permit http:// target URLs for local testing only
--bearer-token <jwt>       Optional service JWT stub (never logged)
--fail-on-non-ack          Exit 1 if any message results in RETRY or DLQ
```

## Running locally

From `src/backend/sharewise`:

```bash
./mvnw -B -ntp -o -pl hosts/finance-messaging-gateway -Punit-tests test-compile dependency:build-classpath \
  -Dmdep.includeScope=test -Dmdep.outputFile=target/test-cp.txt
java -cp "hosts/finance-messaging-gateway/target/test-classes:hosts/finance-messaging-gateway/target/classes:$(cat hosts/finance-messaging-gateway/target/test-cp.txt)" \
  de.hsh.favs.sharewise.messaging.simulator.GroupFactCliSimulator \
  --target-url http://127.0.0.1:8443 \
  --allow-plaintext \
  --concurrency 4 \
  --input hosts/finance-messaging-gateway/src/test/resources/simulator/sample-group-facts.jsonl \
  --fail-on-non-ack
```

## Output

One line per processed message (no credentials, payloads or IDs):

```text
line=1 decision=ACK http_status=200 reason=COMMITTED elapsed_ms=12
summary total=3 ack=3 retry=0 dlq=0
```
