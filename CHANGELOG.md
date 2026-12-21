<!-- Keep a Changelog guide -> https://keepachangelog.com -->

# Editor Tab Groups Changelog

## [Unreleased]

### Added

- Hover a collapsed group's label to list its tabs, and click one to open it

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

[Unreleased]: https://github.com/harissabil/intellij-editor-tab-groups/compare/0.1.3-beta...HEAD
[0.1.3-beta]: https://github.com/harissabil/intellij-editor-tab-groups/compare/0.1.2-beta...0.1.3-beta
[0.1.2-beta]: https://github.com/harissabil/intellij-editor-tab-groups/compare/0.1.1-beta...0.1.2-beta
[0.1.1-beta]: https://github.com/harissabil/intellij-editor-tab-groups/compare/0.1.0-beta...0.1.1-beta
[0.1.0-beta]: https://github.com/harissabil/intellij-editor-tab-groups/commits/0.1.0-beta
