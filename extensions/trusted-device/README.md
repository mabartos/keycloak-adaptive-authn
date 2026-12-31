# Trusted Device Extension

Lets users trust their browser after a second factor, and uses it as a risk signal.

## How it works

1. After the second factor, **Trust this device** asks the user, who can rename the proposed device name.
2. On "Yes", a random secret goes into a cookie and its hash into a credential of the user.
3. The **Trusted Device** evaluator and the **Condition - Unrecognized device** read that cookie.
4. The user removes devices in the account console, administrators in the user's *Credentials*.

| Situation (evaluator, `USER_KNOWN` phase) | Score |
|---|---|
| Trusted device | `NEGATIVE_LOW` |
| The user has no trusted device | `VERY_SMALL` |
| The user has trusted devices, not this one | `MEDIUM` |

A score is one signal among others: it does not **guarantee** a second factor on a new device. The condition does.

## Installation

Build with `./mvnw clean install -DskipTests`, copy `target/keycloak-adaptive-ext-trusted-device-*.jar` and the
core jar into Keycloak's `providers/`, then run `kc.sh build`.

## Browser flow

```
Username Password Form                          REQUIRED
Risk-based second factor                        CONDITIONAL
├── Condition - Unrecognized device             REQUIRED
├── OTP Form                                    REQUIRED
└── Trust this device                           REQUIRED
```

- **Trust this device** trusts whoever reaches it: keep it after the second factor, in the same subflow.
- It stays silent while the user has a required action pending, such as setting up the OTP: the question comes at
  a later sign-in.
- Conditions of a subflow are combined with AND. To also ask for a second factor on a high risk, add a second
  conditional subflow with the risk level condition.

## Configuration

| Setting | Where | Default |
|---|---|---|
| Trust duration (days), 1 to 400, not extended by later logins | **Trust this device** execution | `30` |
| Enabled, trust | Realm settings → Risk-based policies → Trusted Device | enabled, 1.0 |

An invalid duration trusts no device and logs an error.

Every text, including the proposed device name (`adaptiveTrustDeviceDefaultName`, `{0}` the browser, `{1}` the
system), can be overridden in Realm settings → Localization.

## Limits

- The account console has no rename action: to rename a device, remove it and trust it again.
- Resetting the password or removing the OTP does not revoke trusted devices: remove them too.
- Whoever copies the cookie is recognized until the device expires or is removed.

## Providers

| Provider ID | Type |
|---|---|
| `adaptive-trust-device` | Authenticator |
| `conditional-unrecognized-device` | Conditional authenticator |
| `trusted-device-risk-evaluator` | Risk evaluator |
| `adaptive-trusted-device` | Credential provider, and credential type |

## Community maintainer
- [Thomas DELORGE](https://github.com/thomasdelorge)
