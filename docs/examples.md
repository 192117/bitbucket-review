# Review examples

**English** · [Русский](examples.ru.md) · [Project overview](../README.md)

These screenshots show three sample pull requests with fictional names, code and discussions. Select a screenshot to see it at full size.

## PyCharm

**Can the caller tell a missing value from zero?** In `demo.py`, the old `result` function returned zero for both inputs.

1. Open the diff for `demo.py` and compare the removed and added lines.
2. Expand **Ответы** (Replies) under the changed line. The new code preserves `None` and keeps the number `0` as zero.
3. Consider one more input. If the function accepts an empty string, `int("")` will raise an error. Select **В ленте** (Show in timeline) to see whether anyone has discussed that case.

[![PyCharm diff showing both versions of result and comments beneath the changed lines](../intellij/docs/design/diff.png)](../intellij/docs/design/diff.png)

[More PyCharm screenshots](../intellij/docs/design/README.md) · [Plugin setup](../intellij/README.md)

## VS Code and VSCodium

**Can a customer get the entire remaining balance back?** Sample PR #42 changes six files. The screenshot shows VSCodium. The same commands work in VS Code.

1. In **Bitbucket Review**, select the partial refund PR. In **Изменения** (Changes), choose **Открыть общий дифф** (Open combined diff).
2. Find `src/payments/refund.ts`. On line 10 on the right, the condition `amount > available` allows a refund equal to the full positive balance.
3. In **Обсуждения** (Discussions), select the question about a refund matching the balance. Open `tests/refund.test.ts` to check whether a test covers that case.

[![VSCodium showing the six changed files, discussions and combined diff for the refund](../.github/site/vscodium-changes.png)](../.github/site/vscodium-changes.png)

In this example, the customer has already received 1,500 of the original 2,500. The test rejects a refund of 1,200. The diff shows no test for refunding exactly 1,000.

With an [agent connected over MCP](vscode-agents.md), you can ask it to check the same case in **Только чтение** (Read only) mode.

> Compare the changes in refund.ts and refund.test.ts. Show me where the tests cover refunding the exact remaining balance. If the diff shows no such test, say so. Do not write anything.

## Changes in the browser

**What total does an empty cart produce?** PR #17 changes 112 files. Start with a file that has a discussion icon in the tree.

1. On the pull request page, open **Changes** next to **Diff**. Type `orders/service.py` in the path filter and select `src/orders/service.py`.
2. Compare the added lines 13–14 with the old calculation. If the cart is empty, the function immediately returns `Decimal("0.00")`.
3. Read the reply under line 15. The author says they added a test. Clear the filter and open `tests/orders/test_service.py` to check the changes against that reply.

[![Changes showing the file tree, the order calculation and the author's reply below line 15](../.github/site/browser-changes.png)](../.github/site/browser-changes.png)

The sample diff shows no empty-cart test. Ask the author where to find it before resolving the discussion.

[Install the extension](../browser/README.md) · [Open this example without connecting to Bitbucket](../browser/README.md#offline-preview)
