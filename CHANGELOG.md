<!-- Keep a Changelog guide -> https://keepachangelog.com -->

# Editor Tab Groups Changelog

## [Unreleased]

## [0.3.0-beta] - 2026-12-25

### Added

- Simplified Chinese translation, corrections are welcome (新增简体中文翻译，欢迎指正)

### Fixed

- The tooltip of the "+N" badge now reads "1 more tab" or "3 more tabs" instead of "3 more tab(s), click to expand"

## [0.2.1-beta] - 2026-12-22

### Changed

- A tab dragged next to a collapsed group no longer joins it
- A tab joins a group when it is dropped on it, and stays outside when it is dropped beside it
- The group lights up while a dragged tab would join it, and a line shows a place at its start or end
- The label stays with the group while its first tab is dragged

### Fixed

- The tab list didn't open when the mouse moved straight from one collapsed group to another
- A group couldn't be dragged to the right of the group next to it
- A tab dropped to the left of a one-tab group joined it
- A tab dropped on a group's label didn't move
- A tab dragged slightly off the tab bar sometimes lost its group when it was dropped
- A click next to a collapsed group's label opened its first tab instead of expanding the group

## [0.2.0-beta] - 2026-12-22

### Added

- Hover a collapsed group's label to list its tabs, and click one to open it

### Fixed

- Tabs came back in the wrong order, or past other groups, when a group was expanded
- A collapsed group moved when its first tab was closed
- A shadow and a close button were drawn over the group label while a group collapsed or expanded
- The first tab's title disappeared when a group was collapsed and expanded quickly

## [0.1.3-beta] - 2026-12-20

### Fixed

- Dragging a tab into a group failed when the drag moved slightly above or below the tab bar
- A tab dragged out of a group and dropped right beside it stayed in the group

## [0.1.2-beta] - 2026-11-11

### Changed

- Support IntelliJ-based IDEs 2026.3

## [0.1.1-beta] - 2026-10-29

### Fixed

- Group label drawn over the wrong tab, or at the left edge, when the tab bar scrolls with many open tabs

## [0.1.0-beta] - 2026-10-29

### Added

- Named, colored tab groups in the editor tab bar: Add Tab to New Group, Add Tab to Group, Remove from Group
- Collapse and expand a group by clicking its label; collapsed tabs stay open, and the selected tab stays visible until you switch away
- Drag tabs into and out of groups, and drag a group's label to move the whole group
- Group panel on the label's context menu: rename, color, copy file paths, ungroup, save and close, delete
- Reopen Saved Tab Group for groups that were saved and closed
- Separate groups per editor split, kept across IDE restarts

[Unreleased]: https://github.com/harissabil/intellij-editor-tab-groups/compare/0.3.0-beta...HEAD
[0.3.0-beta]: https://github.com/harissabil/intellij-editor-tab-groups/compare/0.2.1-beta...0.3.0-beta
[0.2.1-beta]: https://github.com/harissabil/intellij-editor-tab-groups/compare/0.2.0-beta...0.2.1-beta
[0.2.0-beta]: https://github.com/harissabil/intellij-editor-tab-groups/compare/0.1.3-beta...0.2.0-beta
[0.1.3-beta]: https://github.com/harissabil/intellij-editor-tab-groups/compare/0.1.2-beta...0.1.3-beta
[0.1.2-beta]: https://github.com/harissabil/intellij-editor-tab-groups/compare/0.1.1-beta...0.1.2-beta
[0.1.1-beta]: https://github.com/harissabil/intellij-editor-tab-groups/compare/0.1.0-beta...0.1.1-beta
[0.1.0-beta]: https://github.com/harissabil/intellij-editor-tab-groups/commits/0.1.0-beta
