package app.shiori.ui.screens.category

/**
 * Strings and test tags for the T14 category screens.
 *
 * Deliberately local rather than added to the shared `ShioriStrings` / `ShioriTestTags`: four UI
 * tasks are being written in parallel against those files, and this task's contract says to touch
 * only its own screens plus a few wiring lines (+ the ADR renumbering).
 */
object CategoryStrings {
    val categoriesTitle = "分类"
    val defaultCategory = "默认分类"
    val newCategory = "新建分类"
    val categoryNameLabel = "分类名称"
    val rename = "重命名"
    val delete = "删除"
    val moveUp = "上移"
    val moveDown = "下移"
    val cancel = "取消"
    val confirm = "确定"
    val save = "保存"
    val mangaCount: (Int) -> String = { "$it 部" }

    val deleteTitle: (String) -> String = { "删除分类「$it」" }
    val deleteTagTitle: (String) -> String = { "删除标签「$it」" }
    val deleteBody = "选择其中漫画的处理方式。删除后分类本身不可恢复。"
    val deleteKeepManga = "仅删除分类（漫画回到默认分类）"
    val deleteWithManga = "删除分类并移出书架"
    val cannotRenameDefault = "默认分类不能重命名"
    val cannotDeleteDefault = "默认分类不能删除"
    val duplicateName = "已存在同名分类"
    val invalidName = "名称不能为空"
    val saved = "已保存"
    val deleted = "已删除"
    val reordered = "顺序已更新"
    val failed: (String) -> String = { "操作失败：$it" }

    val sortTagsTitle = "排序标签"
    val sortTagsEntry = "排序标签"
    val newTag = "新建标签"
    val tagNameLabel = "标签名称"
    val sortTagsEmpty = "还没有排序标签"
    val sortTagsEmptyHint = "排序标签用来给书架分组排序；新建后可以用上移/下移调整顺序"
    val duplicateTag = "已存在同名标签"

    val bySourceTitle = "按来源"
    val bySourceEntry = "按来源查看"
    val bySourceEmpty = "书架还是空的"
    val bySourceEmptyHint = "先把作品加入书架，这里会按扩展来源分组显示"
    val unknownSource = "未知来源"

    val categoryDetailIn = "此分类中的漫画"
    val categoryDetailOut = "书架上的其他漫画"
    val categoryDetailEmpty = "这个分类还没有漫画"
    val categoryDetailEmptyHint = "在下方勾选书架里的作品，批量加入这个分类"
    val addSelected: (Int) -> String = { "加入分类（$it）" }
    val removeSelected: (Int) -> String = { "移出分类（$it）" }
    val noOtherManga = "书架里没有其他作品"
    val selectedCount: (Int) -> String = { "已选 $it 部" }
    val back = "返回"
    val categoriesEntry = "分类"
    val categoriesHint = "管理分类、排序标签与来源分组"
}

object CategoryTestTags {
    const val LIST_SCREEN = "category-list-screen"
    const val LIST = "category-list"
    const val CREATE_FAB = "category-create-fab"
    const val SORT_TAGS_ENTRY = "category-sort-tags-entry"
    const val BY_SOURCE_ENTRY = "category-by-source-entry"
    const val RENAME_DIALOG = "category-rename-dialog"
    const val DELETE_DIALOG = "category-delete-dialog"
    const val DELETE_KEEP_MANGA = "category-delete-keep"
    const val DELETE_WITH_MANGA = "category-delete-with-manga"
    const val NAME_FIELD = "category-name-field"
    const val CONFIRM = "category-confirm"

    fun row(id: Long) = "category-row-$id"
    fun moveUp(id: Long) = "category-move-up-$id"
    fun moveDown(id: Long) = "category-move-down-$id"
    fun rename(id: Long) = "category-rename-$id"
    fun delete(id: Long) = "category-delete-$id"

    const val DETAIL_SCREEN = "category-detail-screen"
    const val DETAIL_MEMBER = "category-detail-member"
    const val DETAIL_OTHER = "category-detail-other"
    const val DETAIL_EMPTY = "category-detail-empty"
    const val DETAIL_SELECTED = "category-detail-selected"
    const val DETAIL_REMOVE = "category-detail-remove"
    const val DETAIL_ADD = "category-detail-add"

    fun member(mangaId: Long) = "category-member-$mangaId"
    fun other(mangaId: Long) = "category-other-$mangaId"
    fun memberCheck(mangaId: Long) = "category-member-check-$mangaId"
    fun otherCheck(mangaId: Long) = "category-other-check-$mangaId"

    const val SORT_TAG_SCREEN = "sort-tag-screen"
    const val SORT_TAG_LIST = "sort-tag-list"
    const val SORT_TAG_CREATE_FAB = "sort-tag-create-fab"
    const val SORT_TAG_EMPTY = "sort-tag-empty"
    const val SORT_TAG_DELETE_DIALOG = "sort-tag-delete-dialog"

    fun tag(name: String) = "sort-tag-$name"
    fun tagMoveUp(name: String) = "sort-tag-up-$name"
    fun tagMoveDown(name: String) = "sort-tag-down-$name"
    fun tagDelete(name: String) = "sort-tag-delete-$name"

    const val BY_SOURCE_SCREEN = "source-category-screen"
    const val BY_SOURCE_LIST = "source-category-list"
    const val BY_SOURCE_EMPTY = "source-category-empty"

    fun sourceGroup(sourceId: Long) = "source-group-$sourceId"
}
