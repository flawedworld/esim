# GrapheneOS eSIM (Local Profile Assistant)

Open-source Local Profile Assistant (LPA) for [GrapheneOS](https://grapheneos.org).

Implements the GSMA SGP.22 RSP v2.x protocol, exposes the
`android.service.euicc.EuiccService` contract so the framework, Settings,
and carrier apps route every embedded-subscription operation through this
app, and provides a Material 3 Compose UI for managing eSIM profiles.

This app is bundled with GrapheneOS as a privileged `system_ext` app,
signed with the platform certificate.

## Build

In-tree (canonical), from a GrapheneOS / AOSP source tree:

```
m eSIM
```

## eUICC access

The LPA talks to the eUICC's ISD-R applet over the standard OMAPI API
(`android.se.omapi`). Access to that logical channel is gated by the
eUICC's on-card access-control rules (ARF/ARA-M), which are a security
control the app honours; it does not ship, require, or recommend any
mechanism to bypass them. It works on eUICCs whose on-card access rules
permit the LPA's certificate.

## Permissions

The app holds only the privileged permissions it actually uses
(`WRITE_EMBEDDED_SUBSCRIPTIONS`, `READ_PRIVILEGED_PHONE_STATE`,
`MODIFY_PHONE_STATE`), granted via the privapp allowlist in
`etc/permissions/app.grapheneos.esim.xml`. See that file for the
rationale and for the permissions deliberately not requested.

## License

MIT — see `LICENSE`.
