# Security notes

## Secrets

Never commit:

- `src/main/resources/application.properties`
- `src/main/resources/application.properties.local`
- cloud credential JSON files
- `.env` files

Use the `*.example` templates only. Before the first public push, confirm secrets are not in git history:

```bash
git status
git check-ignore -v src/main/resources/application.properties
# Should report that the file is ignored
```

If a secret was ever committed, rotate it immediately (Azure, OpenAI, Mathpix, database password) and scrub history before publishing.

## Default seed user

`SeedUsers.sql` creates `icrtest` / `password` for local demos. Change this password (or delete the user) on any shared or public deployment.
