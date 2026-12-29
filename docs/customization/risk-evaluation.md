# Customizing risk evaluation

The default engine runs each evaluator in the caller's Keycloak session and transaction.
Keep model access and scoring on that thread. If an evaluator needs independent network
lookups, see [Making remote calls from a custom evaluator](remote-calls.md).

## Configure evaluation timeouts

Each authentication phase has a shared evaluator budget (2,500 ms by default). Once it expires,
the engine starts no further evaluators or retries. A running call can finish after the deadline and
its result still contributes to the score. Configure timeouts on the HTTP client as well.
Continuous evaluation runs each enabled evaluator once without the authentication budget.

## Upgrade an existing deployment

Remove any `default-mutiny` risk engine selection when upgrading. The engine provider ID
is `default`. Java 21 preview flags are no longer required.

Custom `RiskScoreAlgorithm` implementations must now accept `List<EvaluatorResult>` in
`evaluateRisk`. Each snapshot contains the evaluator's provider ID, risk, trust, and total
duration across attempts. Results arrive in execution order and can include invalid scores.
Audit entries now identify evaluators by provider ID, for example `time-pattern=MEDIUM`.
