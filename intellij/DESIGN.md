# Bitbucket Review design

**English** · [Русский](DESIGN.ru.md) · [Project overview](../README.md)

Reviewers read changes, follow discussions and sometimes switch to editing. At every step, they should be able to tell which pull request is open, which revision they are looking at and who will see their next reply.

## Choosing components

1. Look for an existing component in the installed JetBrains platform first. Compare the built-in GitLab and GitHub views at the same scale and theme. Preserve keyboard actions, focus behavior, row heights, icons and popup behavior. Follow the JetBrains guides on [plugin UX](https://plugins.jetbrains.com/docs/intellij/plugin-user-experience.html), [tool windows](https://plugins.jetbrains.com/docs/intellij/tool-window.html) and [layout](https://plugins.jetbrains.com/docs/intellij/layout.html).
2. Keep the dimensions and spacing provided by native components. For example, `CodeReviewChatItemUIUtil.ComponentType` and `CodeReviewTimelineUIUtil` determine how avatars, text and replies line up. Keep the Bitbucket protocol and user permissions in the plugin's models.
3. For custom containers, use [ReviewStyle.java](src/main/java/dev/bbreview/ReviewStyle.java) and [Ui.java](src/main/java/dev/bbreview/Ui.java). Use spacing to group related elements as in [Fluent](https://fluent2.microsoft.design/layout), name spacing by purpose as in [Atlassian](https://atlassian.design/foundations/spacing/) and account for information density as in [Carbon](https://carbondesignsystem.com/building-blocks/foundations/spacing/overview/). The values below are specific to this plugin.

## Spacing and scaling

| Constant | Units at 100% | Use |
| --- | ---: | --- |
| `TIGHT` | 2 | Adjacent metadata lines or a line of help text |
| `RELATED` | 4 | An icon and its label or closely related elements |
| `GAP` | 8 | Actions in one group or small blocks |
| `INSET` | 12 | Panel padding |
| `GROUP` | 16 | Space between groups or adjacent discussions |
| `SECTION` | 24 | Sections and padding in the first-run view |

- Use `inset()` for outer padding and `group()` between groups. In Compact Mode these change from 12 to 8 and from 16 to 12 respectively. Choose other spacing by the relationship between the elements.
- Scale each value once. Pass `px(GAP)` to `BorderLayout`, `FlowLayout` and `WrapLayout`. Pass the unscaled value to `JBUI.Borders.empty`, `JBUI.size`, `FormBuilder` and the JetBrains `VerticalLayout`. Measurements from `FontMetrics` already account for the current font.
- Derive custom component dimensions from the component API, measured text, icon size or available bounds. Name each component-specific threshold clearly and keep it next to the component. Avoid one-off spacing, fonts, corner radii and fixed text heights.

## Color, typography and states

Use a JetBrains factory or a `JBFont` style for the heading. Use the label font for body text and a smaller style with the contextual help color for timestamps and hints. Give the PR title more prominence than the branch, metadata and time. Preserve Git status colors from the IDE scheme and keep selected rows easy to recognize.

Use the theme's warning color. Pair errors, read-only states, drafts and resolved discussions with text or an unambiguous icon. Give each icon button a tooltip and an accessible name. Generate avatars locally with `AvatarIcon`. Their colors come from names and carry no status information.

Give each discussion thread a single border. [ThreadUi](src/main/java/dev/bbreview/ThreadUi.java) controls its border, corner radius and background. Separate open threads from the background and accent the selected thread. Keep the resolved label and reopen action visible for resolved threads. Group replies with their parent. Check contrast in both themes.

## Acceptance criteria by view

| View | What to check |
| --- | --- |
| PR list | Search sits above the filters. Below 320 units of panel width, a short status label is acceptable if the menu shows the full names. The reviewer label and dropdown remain accessible. Loading, no results and connection failure are distinguishable. Users can reset filters or open settings. |
| PR details and file tree | **К списку PR** (Back to the PR list) restores the same filters. The PR number and target branch stay readable. Shorten long names for display only and show the full path on hover. Leave room for both the viewed count and **Общий дифф** (Combined diff). Show the CI result and reviewer status before long names. |
| Timeline | Show author, time, code snippet and actions in reading order. Wrap secondary actions in narrow views. Test expanding, collapsing again, jumping to the file and reading long discussions. |
| Diff | Make viewing, editing and commenting easy to distinguish. Resizing keeps actions visible and comments attached to the right lines. Viewing a diff leaves the branch unchanged. Switching branches requires an explicit action. |
| Reply and submission | Collapsing the editor preserves typed text. The primary action clearly distinguishes saving a draft from publishing. Check availability of **Решить** (Resolve), draft deletion and the number of messages to publish. The SSL warning stays readable. |
| Settings | Align labels and fields within each group. The address, account, mode, SSL risk warning and connection result fit or wrap. Preserve access modes and safe defaults. |

## Verifying visual changes

Run the following commands from the plugin directory with a known local ZIP. You can run a single profile or the full release matrix separately.

```sh
./gradlew check
python3 test-ide.py --theme dark
python3 test-ide.py --theme light --compact --scale 150
./gradlew -PpycharmVersion=2026.3.2 visualMatrix -x buildPlugin -x testClasses
./gradlew -PpycharmVersion=2026.3.2 compareVisual -x buildPlugin -x testClasses
```

- The profiles use the installed PyCharm code and the packaged JAR. A separate JAR supplies test data in a disposable profile. The `--matrix` run combines the selected IDE’s default light and dark themes, normal and compact modes, and scales of 100%, 125% and 150%. Each profile captures the list and details at 280, 360, 480 and 640 logical units wide. Also check the timeline at 360 and 480 and the diff comment at 256. Treat these widths as test cases and let the layout adapt between them.
- Cover a long PR title, two reviewers, 112 files, nested replies, read-only access, a draft, resolving a discussion, an error and an empty search. After resizing, wait for the editor to process the event. Check which commands are available and whether button bounds fit the viewport.
- Find the results in `build/visual/BitbucketReview-<version>/<theme>-<mode>-<scale>/`. Compare the ZIP's SHA-256 with `matrix.json`. Inspect the PNGs of affected components alongside the previous release at the same widths. Check both themes, narrow and wide views, the largest scale and any suspicious areas. A successful exit code alone cannot establish visual quality.
- To compare against a previous build, combine `--archive dist/BitbucketReview-0.8.0.zip` with `--theme`. Older builds may fail newer checks. Use saved screenshots and describe any differences between test scenarios.
- An isolated headless PyCharm instance renders Swing components on the event dispatch thread (EDT). The captures show component contents. The side-by-side diff divider, system menus, window focus and switching between windows require interactive checks. Form captures omit the native dialog frame.

[Reference screenshots](docs/design/README.md) · [Project skill in Russian](.agents/skills/jetbrains-plugin-design/SKILL.md) · [Release verification](VERIFICATION.md)
