# Shared Bitbucket review behavior

**English** · [Русский](README.ru.md) · [Project overview](../../README.md)

Both clients address a pull request relative to the configured Bitbucket application root.

```text
/rest/api/1.0/projects/{projectKey}/repos/{repositorySlug}/pull-requests/{id}
```

| Resource | Behavior |
| --- | --- |
| PR and `/changes` | Check the revision before displaying or posting a line comment. Page using the returned `nextPageStart`. Never assume that it equals `start + size`. |
| `/activities` | Group replies by parent ID, including replies delivered before their parent. Keep the latest version per ID. Pending messages belong in the private review. |
| `/diff/{path}` | Match path, side and line to the selected revision. Keep stale or ambiguous comments in discussions. |
| `/comments` | Distinguish PR-level, file, line and reply targets. Check the version and allowed operations before changing thread state. |
| `/review` | Load every page of the user's drafts before submitting. Account for drafts from other clients. Never automatically replay an ambiguous write. |

The browser can stream the PR-wide `.diff` and request missing visible files separately. The IDE uses native editors and can read matching Git blobs locally. These are independent implementations.

## Shared example

[activities.json](../fixtures/activities.json) contains a synthetic resolved discussion on the right side of `src/cart.py`, line 8. Reply 12 appears twice. The single visible reply should say “Updated.” Pending message 13 must stay out of the public thread.

The [Java test](../../intellij/src/test/java/dev/bbreview/ContractTest.java) and [JavaScript test](../../browser/tests/api.test.mjs) consume this exact file. Add synthetic cases here for behavior that both clients must share. Never copy a live API response into a fixture.
