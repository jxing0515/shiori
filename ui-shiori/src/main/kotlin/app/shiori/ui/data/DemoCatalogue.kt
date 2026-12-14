package app.shiori.ui.data

import app.shiori.ui.model.BrowseOrder
import app.shiori.ui.model.CataloguePage
import app.shiori.ui.model.ChapterItem
import app.shiori.ui.model.MangaDetails
import app.shiori.ui.model.MangaStatus
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.SourceRef
import kotlinx.coroutines.delay
import kotlin.math.absoluteValue

/**
 * In-memory demo catalogue used until the extension host (T2) and data layer (T3) land.
 *
 * It exists so the M1 acceptance path — 进入源 -> 搜索 -> 看到结果列表 -> 打开详情 -> 看到章节列表 —
 * can be walked inside the real window, and so the screens can be exercised by the UI test
 * without any network. It is not a source implementation and is deleted from the wiring the
 * moment `SourceHostCatalogue` (T6 adapter) exists.
 */
class DemoCatalogue(
    private val latencyMillis: Long = 120L,
    private val pageSize: Int = 8,
) : Catalogue {

    override val description: String =
        "内存演示目录 · 扩展宿主（T2）与数据层（T3）接入后由真实源替换"

    override val isDemo: Boolean = true

    private val sourceList: List<SourceRef> = listOf(
        SourceRef(id = "demo.mangadex", name = "MangaDex", lang = "en", extension = "MangaDex"),
        SourceRef(id = "demo.comick", name = "Comick", lang = "en", extension = "Komikku 英文源"),
        SourceRef(id = "demo.copy", name = "拷贝漫画", lang = "zh", extension = "Komikku 中文源"),
        SourceRef(id = "demo.bato", name = "Bato.to", lang = "en", extension = "Komikku 英文源"),
    )

    private data class Seed(
        val title: String,
        val author: String,
        val artist: String? = null,
        val status: MangaStatus = MangaStatus.ONGOING,
        val genres: List<String> = emptyList(),
        val description: String = "",
    )

    private val catalog: Map<String, List<Seed>> = mapOf(
        "demo.mangadex" to listOf(
            Seed(
                title = "深海图书馆",
                author = "绫濑川",
                status = MangaStatus.ONGOING,
                genres = listOf("奇幻", "日常"),
                description = "海面下沉睡着一座只剩书架的图书馆。值夜的管理员少女每晚整理被潮水送上岸的书，" +
                    "直到某天她在一本没有封面的书里读到了自己的名字。",
            ),
            Seed(
                title = "The Lantern Keeper",
                author = "Iris Vale",
                artist = "Noa Lin",
                status = MangaStatus.ONGOING,
                genres = listOf("Drama", "Supernatural"),
                description = "A lighthouse keeper trades memories for the light that keeps the coast alive.",
            ),
            Seed(
                title = "机械花园的午后",
                author = "白井 澪",
                status = MangaStatus.COMPLETED,
                genres = listOf("科幻", "治愈"),
                description = "退役的维修机器人在废弃温室里学会了给玫瑰浇水，也学会了等待不会回来的人。",
            ),
            Seed(
                title = "第七次列车",
                author = "柊 千夏",
                status = MangaStatus.ONGOING,
                genres = listOf("悬疑", "推理"),
                description = "每晚十一点零七分，月台上都会出现一班不在时刻表里的列车。上车的人，都带着同一桩旧案。",
            ),
            Seed(
                title = "Paper Sky",
                author = "Nell Hart",
                status = MangaStatus.ONGOING,
                genres = listOf("Adventure", "Fantasy"),
                description = "Cartographers of a world stitched from folded paper chase the crease that keeps spreading.",
            ),
            Seed(
                title = "姜饼街十三号",
                author = "林 柚",
                status = MangaStatus.ONGOING,
                genres = listOf("生活", "美食"),
                description = "一间只在雨天营业的点心店，和三个不敢说出口的愿望。",
            ),
            Seed(
                title = "剑与炉火",
                author = "左近 寺",
                status = MangaStatus.ONGOING,
                genres = listOf("奇幻", "冒险"),
                description = "铸剑师收留了一个逃兵，炉火三夜未熄。",
            ),
            Seed(
                title = "Quiet Orbit",
                author = "Sana Okada",
                status = MangaStatus.PUBLISHING_FINISHED,
                genres = listOf("Sci-Fi", "Slice of Life"),
                description = "Two station engineers, one collapsing orbit, and eleven minutes of delay between them.",
            ),
            Seed(
                title = "苔与钟楼",
                author = "宫野 遥",
                status = MangaStatus.COMPLETED,
                genres = listOf("历史", "剧情"),
                description = "钟楼停了二十七年，修钟的人换了一代又一代，只有苔藓记得原来的节拍。",
            ),
            Seed(
                title = "末班地铁的猫",
                author = "小森 志乃",
                status = MangaStatus.ONGOING,
                genres = listOf("治愈", "奇幻"),
                description = "末班车之后，车厢里会多出一只猫。它只对刚辞职的人说话。",
            ),
        ),
        "demo.comick" to listOf(
            Seed(
                title = "雾港的守夜人",
                author = "沉 舟",
                status = MangaStatus.ONGOING,
                genres = listOf("悬疑", "犯罪"),
                description = "港口连续三个雨夜出现无人认领的货柜，守夜人决定打开第四个。",
            ),
            Seed(
                title = "Level Up, Slowly",
                author = "Milo Fern",
                status = MangaStatus.ONGOING,
                genres = listOf("Comedy", "Fantasy"),
                description = "The hero refuses to grind. The demon king is on a strict schedule.",
            ),
            Seed(
                title = "雪国列车员",
                author = "高梨 洸",
                status = MangaStatus.ONGOING,
                genres = listOf("剧情", "生活"),
                description = "一趟开往最北端的慢车，和一个把每个乘客名字都记住的列车员。",
            ),
            Seed(
                title = "A Room of One's Own Rooftop",
                author = "Yuki Amano",
                status = MangaStatus.COMPLETED,
                genres = listOf("Romance", "Slice of Life"),
                description = "Two neighbors share a rooftop, a clothesline, and absolutely no intention of talking.",
            ),
            Seed(
                title = "雨落之前",
                author = "南 みなみ",
                status = MangaStatus.ONGOING,
                genres = listOf("青春", "恋爱"),
                description = "天气预报说今天有雨，她带了两把伞，等一个不会来的人。",
            ),
            Seed(
                title = "The Cartographer's Apprentice",
                author = "Tessa Gray",
                status = MangaStatus.ONGOING,
                genres = listOf("Adventure"),
                description = "Every map he draws is wrong by exactly one street — and that street is where the monsters live.",
            ),
            Seed(
                title = "旧书店的幽灵",
                author = "远野 四季",
                status = MangaStatus.ONGOING,
                genres = listOf("奇幻", "日常"),
                description = "书店打烊后，幽灵会替老板整理书脊，顺便把读者没读完的那页折起来。",
            ),
            Seed(
                title = "夜间巴士 0:20",
                author = "青木 辽",
                status = MangaStatus.ONGOING,
                genres = listOf("悬疑"),
                description = "0 点 20 分发车的巴士，只在票价表上少印一行字。",
            ),
        ),
        "demo.copy" to listOf(
            Seed(
                title = "山与海之间",
                author = "顾 青",
                status = MangaStatus.ONGOING,
                genres = listOf("剧情", "成长"),
                description = "小镇唯一的高铁站开通那天，父亲把修了半辈子的渔船卖了。",
            ),
            Seed(
                title = "长安十二辰",
                author = "墨 白",
                status = MangaStatus.ONGOING,
                genres = listOf("古风", "悬疑"),
                description = "上元灯节，十二个时辰内要找出藏在灯市里的刺客。",
            ),
            Seed(
                title = "我在县城开漫画店",
                author = "阿 栗",
                status = MangaStatus.ONGOING,
                genres = listOf("生活", "日常"),
                description = "一间三十平米的漫画店，和来店里躲雨的形形色色的人。",
            ),
            Seed(
                title = "云上织机",
                author = "宋 小满",
                status = MangaStatus.ONGOING,
                genres = listOf("奇幻", "东方"),
                description = "织女的后人继承了会自己织布的织机，也继承了每到秋天就要缝补天空的差事。",
            ),
            Seed(
                title = "末代守陵人",
                author = "寒 山",
                status = MangaStatus.COMPLETED,
                genres = listOf("历史", "剧情"),
                description = "陵墓封土前的最后一夜，守陵人决定讲一个从没讲过的故事。",
            ),
            Seed(
                title = "夜市第 9 号摊",
                author = "许 半夏",
                status = MangaStatus.ONGOING,
                genres = listOf("美食", "治愈"),
                description = "摆摊二十年，只有第 9 号摊的老板知道客人为什么总在同一个时间点单。",
            ),
            Seed(
                title = "北上列车",
                author = "陈 野",
                status = MangaStatus.ONGOING,
                genres = listOf("公路", "剧情"),
                description = "一张站票，一千四百公里，和一个要当面说清楚的道歉。",
            ),
            Seed(
                title = "猫在图书馆上班",
                author = "白 露",
                status = MangaStatus.ONGOING,
                genres = listOf("治愈", "日常"),
                description = "库管员猫的主要工作是在读者还书时打个哈欠。",
            ),
            Seed(
                title = "武林外送",
                author = "游侠 川",
                status = MangaStatus.ONGOING,
                genres = listOf("武侠", "喜剧"),
                description = "镖局改行送外卖，侠客的轻功终于有了正经用途。",
            ),
        ),
        "demo.bato" to listOf(
            Seed(
                title = "Glasshouse Season",
                author = "Ada Wren",
                status = MangaStatus.ONGOING,
                genres = listOf("Romance", "Drama"),
                description = "A botanist and a glassblower keep meeting at the same dying orchid.",
            ),
            Seed(
                title = "灰岸",
                author = "井上 澪",
                status = MangaStatus.ONGOING,
                genres = listOf("末世", "剧情"),
                description = "海岸线每年后退三米，人们开始把房子建在船上。",
            ),
            Seed(
                title = "The Quiet Heist",
                author = "Rowan Pike",
                status = MangaStatus.COMPLETED,
                genres = listOf("Crime", "Thriller"),
                description = "Six thieves, one silent alarm, and a plan that depends on nobody talking.",
            ),
            Seed(
                title = "星屑邮局",
                author = "小松 灯",
                status = MangaStatus.ONGOING,
                genres = listOf("科幻", "治愈"),
                description = "寄往已毁灭星球的信，需要贴三倍邮资，也真的会有人收。",
            ),
            Seed(
                title = "Kite Season",
                author = "Hana Bell",
                status = MangaStatus.ONGOING,
                genres = listOf("Slice of Life"),
                description = "Every spring the town flies kites for the people who left; this spring one of them comes back.",
            ),
            Seed(
                title = "秩序的裂缝",
                author = "北村 圭",
                status = MangaStatus.ONGOING,
                genres = listOf("悬疑", "社会"),
                description = "一份被删改了七次的市政报告，和七个坚持署名的公务员。",
            ),
            Seed(
                title = "海边的旧唱机",
                author = "森 ひとみ",
                status = MangaStatus.COMPLETED,
                genres = listOf("治愈", "音乐"),
                description = "唱片行倒闭前，老板要送出最后一百张黑胶。",
            ),
            Seed(
                title = "Hunter's Ledger",
                author = "Kade Morrow",
                status = MangaStatus.ONGOING,
                genres = listOf("Fantasy", "Action"),
                description = "A monster hunter's ledger records debts instead of kills.",
            ),
        ),
    )

    private val chapterCache = HashMap<String, List<ChapterItem>>()

    override suspend fun sources(): List<SourceRef> = withLatency { sourceList }

    override suspend fun popular(sourceId: String, page: Int): CataloguePage = withLatency {
        pageOf(sourceId, page) { seeds -> seeds }
    }

    override suspend fun latest(sourceId: String, page: Int): CataloguePage = withLatency {
        // Deterministic "recently updated" ordering: rotate the popular list by three.
        pageOf(sourceId, page) { seeds -> seeds.drop(3) + seeds.take(3) }
    }

    override suspend fun search(sourceId: String, query: String, page: Int): CataloguePage = withLatency {
        val seeds = seedsFor(sourceId)
        val needle = query.trim().lowercase()
        val hits = if (needle.isEmpty()) {
            emptyList()
        } else {
            seeds.withIndex()
                .filter { (_, seed) ->
                    seed.title.lowercase().contains(needle) ||
                        seed.author.lowercase().contains(needle) ||
                        seed.genres.any { it.lowercase().contains(needle) } ||
                        seed.description.lowercase().contains(needle)
                }
                .sortedByDescending { (_, seed) -> seed.title.lowercase().startsWith(needle) }
                .toList()
        }
        val summaries = hits.map { (index, seed) -> summaryOf(sourceId, index, seed) }
        pageSlice(summaries, page)
    }

    override suspend fun details(sourceId: String, mangaUrl: String): MangaDetails = withLatency {
        val seeds = seedsFor(sourceId)
        // URL form: demo://<source>/<index>/<titleHash> — the index keeps lookups stable.
        val index = DEMO_URL_INDEX.find(mangaUrl)?.groupValues?.get(1)?.toIntOrNull()
            ?: throw CatalogueException("无法解析漫画地址：$mangaUrl")
        if (index !in seeds.indices) {
            throw CatalogueException("找不到漫画：$mangaUrl")
        }
        buildDetails(sourceId, index, seeds[index])
    }

    private fun buildDetails(sourceId: String, index: Int, seed: Seed): MangaDetails {
        val summary = summaryOf(sourceId, index, seed)
        val chapterCount = chapterCountFor(seed)
        val chapters = chapterCache.getOrPut(summary.url) { chaptersFor(summary, chapterCount) }
        return MangaDetails(
            manga = summary.copy(chapterCount = chapters.size),
            chapters = chapters,
        )
    }

    private fun pageOf(
        sourceId: String,
        page: Int,
        order: (List<Seed>) -> List<Seed>,
    ): CataloguePage {
        val seeds = order(seedsFor(sourceId))
        val summaries = seeds.mapIndexed { index, seed -> summaryOf(sourceId, index, seed) }
        return pageSlice(summaries, page)
    }

    private fun pageSlice(items: List<MangaSummary>, page: Int): CataloguePage {
        val safePage = page.coerceAtLeast(1)
        val from = (safePage - 1) * pageSize
        if (from >= items.size) return CataloguePage(emptyList(), hasNextPage = false)
        val to = (from + pageSize).coerceAtMost(items.size)
        return CataloguePage(
            items = items.subList(from, to),
            hasNextPage = to < items.size,
        )
    }

    private fun seedsFor(sourceId: String): List<Seed> =
        catalog[sourceId] ?: throw CatalogueException("未知的源：$sourceId")

    private fun summaryOf(sourceId: String, index: Int, seed: Seed): MangaSummary = MangaSummary(
        sourceId = sourceId,
        url = urlOf(sourceId, seed, index),
        title = seed.title,
        author = seed.author,
        artist = seed.artist,
        description = seed.description,
        genres = seed.genres,
        status = seed.status,
        thumbnailUrl = null,
        coverSeed = seed.title.hashCode() xor (index * 31),
        chapterCount = chapterCountFor(seed),
        unreadCount = if (seed.status == MangaStatus.COMPLETED) 0 else 3,
    )

    private fun urlOf(sourceId: String, seed: Seed, index: Int): String =
        "demo://${sourceId.removePrefix("demo.")}/${index.coerceAtLeast(0)}/${seed.title.hashCode().absoluteValue}"

    private fun chapterCountFor(seed: Seed): Int = 24 + (seed.title.hashCode().absoluteValue % 96)

    private fun chaptersFor(manga: MangaSummary, count: Int): List<ChapterItem> {
        val isZh = sourceList.firstOrNull { it.id == manga.sourceId }?.lang == "zh"
        val scanlators = listOf("官方", "汉化组 · 拾光", "汉化组 · 夜航")
        return (count downTo 1).map { number ->
            ChapterItem(
                url = "${manga.url}/chapter/$number",
                name = if (isZh) "第 $number 话" else "Chapter $number",
                chapterNumber = number.toFloat(),
                scanlator = scanlators[number % scanlators.size],
                uploadedAt = DEMO_NOW_MILLIS - number * 86_400_000L,
                read = number <= count - 3,
                pageCount = 16 + (number % 9),
            )
        }
    }

    private suspend fun <T> withLatency(block: () -> T): T {
        if (latencyMillis > 0) delay(latencyMillis)
        return block()
    }

    private companion object {
        /** Fixed "now" so chapter dates and ordering never shift between runs (test stability). */
        const val DEMO_NOW_MILLIS = 1_766_000_000_000L
        val DEMO_URL_INDEX = Regex("demo://[^/]+/(\\d+)/")
    }
}

