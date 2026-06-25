## Realm Setup for Adaptive Authentication

If you are adding the extension to an **existing realm** (rather than importing the provided `adaptive-realm.json`), you need to configure the following settings.

### 1. Server Configuration

The `declarative-ui` feature must be enabled on the Keycloak server. It is required for the **Risk-based policies** configuration tab in the Admin Console.

```
kc.sh start --features=declarative-ui
```

Or via environment variable:

```
KC_FEATURES=declarative-ui
```

### 2. Events Configuration

The extension relies on login events to track authentication attempts and compute risk scores.

In the Admin Console, go to **Realm Settings > Events > User events settings**:

- **Save user events** - `ON`
- **Expiration** - set to a reasonable retention period (e.g. `730` days / 2 years)
- **Saved event types** - add at least: `LOGIN`, `LOGIN_ERROR`

Under **Event listeners**, add:

- `login-events-adaptive-authn`

This listener captures login events used by the risk engine for evaluating user behavior.

#### Risk evaluation audit (optional)

To persist risk evaluation summaries (login and continuous remediation) in the user event store:

1. In **Authentication → Risk-based policies**, enable **Risk evaluation audit events**.
2. In **Realm settings → Events → User events settings**:
   - **Save user events** — `ON`
   - **Saved event types** — add **`Custom required action`** (Keycloak has no extension-specific event type yet, see [Custom EventType #15288](https://github.com/keycloak/keycloak/issues/15288)).

After a login, one event is stored with detail:

- `custom_required_action=adaptive-risk-evaluation`
- Numeric scores and simple levels (`adaptive_*_level`: `LOW` / `MEDIUM` / `HIGH`) for `BEFORE_AUTHN` (if run), `USER_KNOWN`, and overall risk
- Per-evaluator decision (one `Evaluator=SCORE` or `Evaluator=INVALID:reason` per line, sorted by severity).

When continuous evaluation revokes sessions (score ≥ threshold), one event is stored with `custom_required_action=adaptive-risk-remediation`, `adaptive_phase=CONTINUOUS`, `adaptive_remediation=sessions_revoked`, continuous score, `adaptive_continuous_level`, and evaluators.

Filter in **Events → User events** by those detail values (`adaptive-risk-evaluation` vs `adaptive-risk-remediation`) to distinguish login audit, remediation, and real required actions.

#### Risk policy change audit (optional)

Native admin events already capture the full tab JSON when **Include representation** is enabled on admin events.

For **updates only** on the **Risk-based policies** tab, you can enable an extra diff-oriented admin event from **Authentication → Risk-based policies**:

1. Enable **Risk policy change audit (admin events)** on the tab.
2. In **Realm settings → Events → Admin events settings**:
   - **Save admin events** — `ON`

On save, when at least one setting changed, one additional admin event is stored (`resourceType` = `ADAPTIVE_RISK_CONFIG`) with one detail per changed attribute:

- detail key = attribute name (e.g. `adaptive-audit-events-enabled`, `adaptive-engine-enabled`)
- detail value = `old > new` (e.g. `false > true`, `1500 > 2500`)

No event on create, and no event on update when nothing changed.

### 3. Client role scores (`ClientRoleRiskEvaluator`, optional)

By default, client roles are scored using Keycloak prefix heuristics (`manage-*` → `MEDIUM`, `create-*` → `SMALL`, `view-*` / `query-*` → `NONE`, etc.), consistent with realm role evaluation.

To override a role's default score, set attribute `adaptive-client-role-riskScore` on the role (Admin Console: **Clients → {client} → Roles → {role} → Attributes**, or realm import / REST).

| Attribute | Example |
|-----------|---------|
| `adaptive-client-role-riskScore` | `HIGH` |

Allowed values (case-insensitive): `NEGATIVE_HIGH`, `NEGATIVE_LOW`, `NONE`, `VERY_SMALL`, `SMALL`, `MEDIUM`, `HIGH`, `VERY_HIGH`, `EXTREME`. Any other value is ignored with a warning.

- **No attribute** — prefix heuristics apply.
- **Attribute set** — explicit score overrides prefix heuristics for that role.
- **Explicit `NONE`** — intentional neutral override (e.g. to neutralize a `manage-*` role on a custom app).

Only roles directly assigned to the user are scored, not roles inherited from groups or composite roles.

The attribute is only read by the client role evaluator. The realm role evaluator also scores directly assigned client roles by their name, so disable it if an override must lower the score of a `manage-*` or `create-*` role.

Role scoring is evaluated at login only (`ClientRoleRiskEvaluator`, phase `USER_KNOWN`).
