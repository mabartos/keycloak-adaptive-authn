# Customizing risk evaluation

The default engine runs evaluators sequentially in the Keycloak transaction for their phase.
Keep model access and scoring on that thread. If an evaluator needs independent network
lookups, see [Making remote calls from a custom evaluator](remote-calls.md).

## Adjust evaluator influence for a login

In a conditional subflow, add **Adjust evaluator influence** as a required execution.
For a finance client, set **Influence on risk** to `INCREASED` and select
`known-location-risk-evaluator` and `default-browser-risk-factor-evaluator` under
**Evaluators**. The execution applies the adjustment only to those two evaluators.
An empty selection applies no adjustment. The flow still determines the response
to the overall risk level.

Place the subflow before the first risk evaluator execution to cover both login phases,
including background evaluation. For conditions that need an identified user, place it
after credentials and before the user-known evaluation, selecting `USER_KNOWN` evaluators.
Once background evaluation starts, later adjustments skip `BEFORE_AUTHN` evaluators
even while their results are pending. They still apply to selected `USER_KNOWN`
evaluators. Adjustments never recalculate stored scores.

With log-odds scoring, `REDUCED`, `DEFAULT`, and `INCREASED` multiply positive
evidence after trust weighting by 0.75, 1, and 1.25 respectively. Reassuring and neutral
signals retain their original contributions. The last matching execution wins for each
selected evaluator, so `DEFAULT` resets an earlier adjustment. Selection only affects
enabled evaluators during this login. Continuous evaluation and other algorithms ignore
these settings.

## Configure evaluation timeouts

Each synchronous authentication phase has a shared evaluator budget (2,500 ms by default). Once it expires,
the engine starts no further evaluators or retries. A running call can finish after the deadline and
its result still contributes to the score. Configure timeouts on the HTTP client as well.
Continuous evaluation runs each enabled evaluator once without the authentication budget.

## Start checks while the user enters credentials

By default, `BEFORE_AUTHN` runs in the background, including for existing flows that omit
`backgroundBeforeAuthn`. The bundled `adaptive` realm already has the required executions
in this order.

1. Run the risk evaluator before the login form. **Background result wait (ms)**
   (`backgroundWaitMillis`) defaults to 500 ms and accepts 1 to 10,000 ms.
2. Validate the username and password.
3. Run the risk evaluator configured to require a known user. Place every risk condition after
   this execution. The first phase score becomes available here.

If your flow needs the score before showing the form or has no required user-known evaluation,
disable **Run the before-authentication phase in the background** (`backgroundBeforeAuthn=false`)
on the first evaluator.

With background processing enabled, the entire first phase runs in a fresh transaction after the form request commits.
The worker resolves its own realm and client and uses captured browser, OS, and IP data.
It never opens the browser's authentication session. reCAPTCHA receives the token and
configuration ID separately and loads its API key from server configuration.

The worker runs evaluators sequentially. Location lookups use the usual `getData()` path,
which calls `initData()` on a cache miss. If a remote lookup returns no location, the login
remembers that outcome for the same IP. A skipped evaluator leaves the lookup available
to later phases. `RiskEvaluator.isRemote()` describes an evaluator
and does not change its scheduling.

| Limit | Starts when | Effect |
| --- | --- | --- |
| 5 seconds | Background evaluation begins | The engine stops starting evaluators and retries. GeoIP and reCAPTCHA cap pool, connect and read timeouts at the remaining budget. |
| 500 ms by default | Credentials have been validated and the result is pending | Bounds the wait on Keycloak's cluster future. A ready result requires no wait. |

The HTTP limits apply per operation. A running evaluator can finish after five seconds.
The worker flags an overrun even if it happens in the last evaluator.

A timeout makes the configured simple or advanced fallback level the minimum risk level
for the login decision. Both default to `MEDIUM`. Higher risk from available evidence still
applies. Late results cannot change the decision. The location context can reuse cached data
but skips another remote lookup after a timeout. A mismatched, expired, or replayed attempt
stops login. Storage and task submission can add latency beyond the future wait.

Custom `BEFORE_AUTHN` evaluators must work without a browser request, authentication session,
or user when background processing is enabled. See [remote calls](remote-calls.md) to opt
into parallel I/O. A cluster lock and expiring single-use claim guard against duplicate
execution. Abandoned results expire with the authentication session lifetime (minimum 10 seconds).

## Upgrade an existing deployment

Remove any `default-mutiny` risk engine selection when upgrading. The engine provider ID
is `default`. Java 21 remains the minimum supported version. Preview features are no longer required.

Custom `RiskEngine` implementations must implement `evaluateBeforeAuthn` for worker execution
and `finishBeforeAuthn` for aggregation in the login request.

Custom `RiskScoreAlgorithm` implementations must now accept `List<EvaluatorResult>` in
`evaluateRisk`. Each snapshot contains the evaluator's provider ID, risk, trust, and total
duration across attempts. The engine stores the phase score before it calls `getOverallRisk()`.
Results arrive in execution order and can include invalid scores.
Audit entries now identify evaluators by provider ID, for example `time-pattern=MEDIUM`.
