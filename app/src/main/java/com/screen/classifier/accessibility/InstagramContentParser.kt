package com.screen.classifier.accessibility

import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.ParsedContentUnit

/**
 * Parses Instagram Accessibility tree snapshots into structured [ParsedContentUnit]s
 * for Feed Posts, Reels, and standalone Comments.
 *
 * Calibrated against real Instagram Accessibility Inspector JSON dumps.
 */
object InstagramContentParser {

    private const val VIEW_ID_FEED_LIST = "android:id/list"
    private const val VIEW_ID_PROFILE_HEADER = "com.instagram.android:id/row_feed_profile_header"
    private const val VIEW_ID_PROFILE_NAME = "com.instagram.android:id/row_feed_photo_profile_name"
    private const val VIEW_ID_PROFILE_IMAGE = "com.instagram.android:id/row_feed_photo_profile_imageview"
    private const val VIEW_ID_SECONDARY_LABEL = "com.instagram.android:id/secondary_label"
    private const val VIEW_ID_FEED_PHOTO = "com.instagram.android:id/row_feed_photo_imageview"
    private const val VIEW_ID_VIDEO_CONTAINER = "com.instagram.android:id/video_container"
    private const val VIEW_ID_FEED_BUTTONS = "com.instagram.android:id/row_feed_view_group_buttons"
    private const val VIEW_ID_COMMENT_TEXT = "row_comment_textview_comment"
    private const val VIEW_ID_IG_TEXT = "ig_text"

    private val SPONSORED_MARKERS = listOf(
        "sponsored",
        "paid partnership",
        "gesponsert",
        "publicidad",
        "sponsorisé",
        "patrocinado",
    )

    private val COMMENT_SAID_REGEX = Regex("""^([A-Za-z0-9._]{1,40})\s+said\s+(.+)$""", RegexOption.DOT_MATCHES_ALL)
    private val POSTED_BY_REGEX = Regex("""^([A-Za-z0-9._]{1,40})\s+posted\s+a\s+""", RegexOption.IGNORE_CASE)
    private val PROFILE_PIC_REGEX = Regex("""^Profile picture of\s+([A-Za-z0-9._]{1,40})$""", RegexOption.IGNORE_CASE)
    private val HANDLE_REGEX = Regex("""^[A-Za-z0-9._]{1,40}$""")

    fun parse(snapshot: AccessibilityTreeSnapshot): List<ParsedContentUnit> {
        if (!PackageFilter.shouldInspectNodeHierarchy(snapshot.packageName)) {
            return emptyList()
        }

        val results = mutableListOf<ParsedContentUnit>()

        // 1. Extract standalone Comments (and replies) from the Comments sheet if open.
        extractComments(snapshot.root, results)

        // 2. Extract Feed Posts, inline Reels, and inline preview comments from the Home Feed.
        val feedList = findFirstNode(snapshot.root) { it.viewIdResourceName == VIEW_ID_FEED_LIST }
        if (feedList != null) {
            extractFeedItems(feedList, results)
        } else if (results.isEmpty()) {
            // 3. Fallback for full-screen Reels player (Reels tab).
            extractFullScreenReel(snapshot.root, results)
        }

        return results
    }

    private fun extractComments(
        root: AccessibilityNodeSnapshot,
        out: MutableList<ParsedContentUnit>,
    ) {
        fun walk(node: AccessibilityNodeSnapshot, siblings: List<AccessibilityNodeSnapshot>, indexInParent: Int) {
            if (isCommentTextNode(node)) {
                val commentText = node.text?.let(ContentUnitRepository::normalizeText)
                if (!commentText.isNullOrBlank()) {
                    val author = extractCommentAuthor(node, siblings, indexInParent)
                    out.add(
                        ParsedContentUnit(
                            contentType = ContentType.COMMENT,
                            text = commentText,
                            authorHandle = author,
                            isSponsored = false,
                            isTruncated = ContentUnitRepository.isTruncatedCaption(commentText),
                        ),
                    )
                }
            }
            node.children.forEachIndexed { idx, child ->
                walk(child, node.children, idx)
            }
        }
        walk(root, emptyList(), 0)
    }

    private fun isCommentTextNode(node: AccessibilityNodeSnapshot): Boolean {
        val vid = node.viewIdResourceName ?: return false
        return vid == VIEW_ID_COMMENT_TEXT || vid.endsWith(":id/$VIEW_ID_COMMENT_TEXT")
    }

    private fun extractCommentAuthor(
        commentNode: AccessibilityNodeSnapshot,
        siblings: List<AccessibilityNodeSnapshot>,
        indexInParent: Int,
    ): String? {
        val cd = commentNode.contentDescription?.trim()
        if (!cd.isNullOrEmpty()) {
            val match = COMMENT_SAID_REGEX.matchEntire(cd)
            if (match != null) {
                return match.groupValues[1]
            }
        }

        // Fallback: look backwards at immediate siblings for the author button (e.g. Button[ig_text]).
        for (i in (indexInParent - 1) downTo (indexInParent - 3).coerceAtLeast(0)) {
            val sibling = siblings[i]
            val vid = sibling.viewIdResourceName
            val cls = sibling.className ?: ""
            if ((vid == VIEW_ID_IG_TEXT || vid?.contains("author", ignoreCase = true) == true) &&
                cls.endsWith("Button")
            ) {
                val candidate = cleanHandle(sibling.text)
                if (candidate != null) return candidate
            }
        }
        return null
    }

    private data class FeedPostContext(
        var authorHandle: String? = null,
        var contentType: ContentType = ContentType.FEED_POST,
        var isSponsored: Boolean = false,
        var mediaTop: Int? = null,
    )

    private fun extractFeedItems(
        feedList: AccessibilityNodeSnapshot,
        out: MutableList<ParsedContentUnit>,
    ) {
        val context = FeedPostContext()

        for (child in feedList.children) {
            // Check for media container (video_container / row_feed_photo_imageview).
            val detectedMediaType = detectFeedMediaType(child)
            if (detectedMediaType != null) {
                context.contentType = detectedMediaType
                context.mediaTop = child.boundsInScreen.top
            }

            // Check for profile header (starts a new post context, preserving adjacent Reel media if overlaid).
            val headerNode = findFirstNode(child) { it.viewIdResourceName == VIEW_ID_PROFILE_HEADER }
            if (headerNode != null) {
                val headerTop = headerNode.boundsInScreen.top
                val mediaOverlapsHeader = context.mediaTop != null &&
                    kotlin.math.abs(headerTop - context.mediaTop!!) <= 120

                val headerAuthor = extractHeaderAuthor(headerNode)
                val headerSponsored = detectSponsoredInSubtree(headerNode)
                val headerSuggestsReel = headerSuggestsReel(headerNode)

                context.authorHandle = headerAuthor
                context.isSponsored = headerSponsored
                if (mediaOverlapsHeader && context.contentType == ContentType.REEL) {
                    // Keep REEL from the immediately preceding overlapping video_container.
                } else {
                    context.contentType = if (headerSuggestsReel) ContentType.REEL else ContentType.FEED_POST
                }
                if (!mediaOverlapsHeader) {
                    context.mediaTop = null
                }
            }

            // Also check for sponsored indicators on CTA / footer blocks of the current post.
            if (headerNode == null && detectSponsoredInSubtree(child)) {
                context.isSponsored = true
            }

            // Extract IgTextLayoutView captions and inline preview comments within this feed block.
            extractFeedTextNodes(
                node = child,
                siblings = feedList.children,
                indexInParent = feedList.children.indexOf(child),
                insideActionBar = child.viewIdResourceName == VIEW_ID_FEED_BUTTONS,
                context = context,
                out = out,
            )
        }
    }

    private fun extractFeedTextNodes(
        node: AccessibilityNodeSnapshot,
        siblings: List<AccessibilityNodeSnapshot>,
        indexInParent: Int,
        insideActionBar: Boolean,
        context: FeedPostContext,
        out: MutableList<ParsedContentUnit>,
    ) {
        val nowInsideActionBar = insideActionBar || node.viewIdResourceName == VIEW_ID_FEED_BUTTONS

        if (isIgTextLayoutView(node)) {
            val rawText = node.text?.let(ContentUnitRepository::normalizeText)
            if (!rawText.isNullOrBlank()) {
                val nextSibling = siblings.getOrNull(indexInParent + 1)
                val isInlineComment = !nowInsideActionBar &&
                    (hasLikeImageInSubtree(node) || (nextSibling != null && hasLikeImageInSubtree(nextSibling)))
                val extractedAuthor = extractAuthorFromTextLayout(node, rawText)
                    ?: if (!isInlineComment) context.authorHandle else null
                val captionText = stripLeadingAuthorPrefix(rawText, extractedAuthor)

                if (captionText.isNotBlank()) {
                    val isTruncated = ContentUnitRepository.isTruncatedCaption(captionText) ||
                        hasMoreButtonChild(node)
                    val contentType = if (isInlineComment) {
                        ContentType.COMMENT
                    } else {
                        context.contentType
                    }
                    out.add(
                        ParsedContentUnit(
                            contentType = contentType,
                            text = captionText,
                            authorHandle = extractedAuthor,
                            isSponsored = if (isInlineComment) false else context.isSponsored,
                            isTruncated = isTruncated,
                        ),
                    )
                }
            }
            return
        }

        node.children.forEachIndexed { idx, child ->
            extractFeedTextNodes(
                node = child,
                siblings = node.children,
                indexInParent = idx,
                insideActionBar = nowInsideActionBar,
                context = context,
                out = out,
            )
        }
    }

    private fun extractFullScreenReel(
        root: AccessibilityNodeSnapshot,
        out: MutableList<ParsedContentUnit>,
    ) {
        val isReelsPlayer = findFirstNode(root) { node ->
            val vid = node.viewIdResourceName ?: return@findFirstNode false
            vid.contains("clips_viewer", ignoreCase = true) ||
                vid.contains("clips_caption", ignoreCase = true) ||
                vid.contains("clips_author", ignoreCase = true) ||
                vid.contains("clips_video", ignoreCase = true)
        } != null

        if (!isReelsPlayer) return

        val authorNode = findFirstNode(root) { node ->
            val vid = node.viewIdResourceName ?: return@findFirstNode false
            vid.contains("clips_author", ignoreCase = true) ||
                vid.endsWith(":id/username") ||
                vid.endsWith(":id/reel_viewer_title")
        }
        val author = cleanHandle(authorNode?.text ?: authorNode?.contentDescription)

        val isSponsored = detectSponsoredInSubtree(root)

        val captionNodes = mutableListOf<AccessibilityNodeSnapshot>()
        collectNodes(root, captionNodes) { node ->
            val vid = node.viewIdResourceName ?: ""
            vid.contains("clips_caption", ignoreCase = true) ||
                vid.endsWith(":id/caption_text") ||
                isIgTextLayoutView(node)
        }

        for (captionNode in captionNodes) {
            val rawText = captionNode.text?.let(ContentUnitRepository::normalizeText)
            if (rawText.isNullOrBlank()) continue
            val resolvedAuthor = extractAuthorFromTextLayout(captionNode, rawText) ?: author
            val captionText = stripLeadingAuthorPrefix(rawText, resolvedAuthor)
            if (captionText.isBlank()) continue
            val isTruncated = ContentUnitRepository.isTruncatedCaption(captionText) ||
                hasMoreButtonChild(captionNode)
            out.add(
                ParsedContentUnit(
                    contentType = ContentType.REEL,
                    text = captionText,
                    authorHandle = resolvedAuthor,
                    isSponsored = isSponsored,
                    isTruncated = isTruncated,
                ),
            )
        }
    }

    private fun detectFeedMediaType(node: AccessibilityNodeSnapshot): ContentType? {
        var foundVideoContainer = false
        var foundReelDescription = false
        var foundPhotoDescription = false

        fun walk(n: AccessibilityNodeSnapshot) {
            val vid = n.viewIdResourceName
            val cd = n.contentDescription?.trim().orEmpty()
            if (vid == VIEW_ID_VIDEO_CONTAINER) {
                foundVideoContainer = true
            }
            if (vid == VIEW_ID_FEED_PHOTO && cd.isNotEmpty()) {
                when {
                    cd.startsWith("Reel by ", ignoreCase = true) -> foundReelDescription = true
                    cd.startsWith("Photo by ", ignoreCase = true) ||
                        cd.startsWith("Carousel", ignoreCase = true) -> foundPhotoDescription = true
                }
            }
            for (ch in n.children) walk(ch)
        }

        walk(node)
        return when {
            foundReelDescription -> ContentType.REEL
            foundPhotoDescription -> ContentType.FEED_POST
            foundVideoContainer -> ContentType.REEL
            else -> null
        }
    }

    private fun extractHeaderAuthor(headerNode: AccessibilityNodeSnapshot): String? {
        val profileNameNode = findFirstNode(headerNode) { it.viewIdResourceName == VIEW_ID_PROFILE_NAME }
        val fromProfileName = cleanHandle(profileNameNode?.text ?: profileNameNode?.contentDescription)
        if (fromProfileName != null) return fromProfileName

        val headerCd = headerNode.contentDescription?.trim()
        if (!headerCd.isNullOrEmpty()) {
            POSTED_BY_REGEX.find(headerCd)?.groupValues?.getOrNull(1)?.let { return it }
        }

        val profileImg = findFirstNode(headerNode) { it.viewIdResourceName == VIEW_ID_PROFILE_IMAGE }
        val imgCd = profileImg?.contentDescription?.trim()
        if (!imgCd.isNullOrEmpty()) {
            PROFILE_PIC_REGEX.matchEntire(imgCd)?.groupValues?.getOrNull(1)?.let { return it }
        }
        return null
    }

    private fun headerSuggestsReel(headerNode: AccessibilityNodeSnapshot): Boolean {
        val headerCd = headerNode.contentDescription.orEmpty()
        if (headerCd.contains("posted a video", ignoreCase = true)) {
            return true
        }
        val secondaryLabel = findFirstNode(headerNode) { it.viewIdResourceName == VIEW_ID_SECONDARY_LABEL }
        val secondaryText = secondaryLabel?.text ?: secondaryLabel?.contentDescription ?: ""
        return secondaryText.contains("Original audio", ignoreCase = true)
    }

    private fun detectSponsoredInSubtree(node: AccessibilityNodeSnapshot): Boolean {
        return findFirstNode(node) { n ->
            val vid = n.viewIdResourceName.orEmpty()
            if (vid.contains("sponsored", ignoreCase = true) || vid.contains("ad_cta", ignoreCase = true)) {
                return@findFirstNode true
            }
            // Only inspect short label nodes (headers/badges), not full user captions, to avoid false positives.
            if (isIgTextLayoutView(n)) return@findFirstNode false
            val txt = n.text?.trim().orEmpty()
            val cd = n.contentDescription?.trim().orEmpty()
            matchesSponsoredLabel(txt) || matchesSponsoredLabel(cd)
        } != null
    }

    private fun matchesSponsoredLabel(value: String): Boolean {
        if (value.isEmpty() || value.length > 60) return false
        val lower = value.lowercase()
        return SPONSORED_MARKERS.any { marker ->
            lower == marker || lower.startsWith("$marker ") || lower.startsWith("$marker·") || lower.startsWith("$marker ·")
        }
    }

    private fun isIgTextLayoutView(node: AccessibilityNodeSnapshot): Boolean {
        val cls = node.className ?: return false
        return cls.endsWith("IgTextLayoutView")
    }

    private fun hasLikeImageInSubtree(node: AccessibilityNodeSnapshot): Boolean {
        return findFirstNode(node) { n ->
            val cls = n.className.orEmpty()
            val cd = n.contentDescription?.trim().orEmpty()
            cls.endsWith("ImageView") && (cd.equals("Like", ignoreCase = true) || cd.equals("Unlike", ignoreCase = true))
        } != null
    }

    private fun hasMoreButtonChild(node: AccessibilityNodeSnapshot): Boolean {
        return node.children.any { child ->
            val cd = child.contentDescription?.trim().orEmpty()
            cd.equals("more", ignoreCase = true) || cd.equals("mehr", ignoreCase = true)
        }
    }

    private fun extractAuthorFromTextLayout(
        node: AccessibilityNodeSnapshot,
        rawText: String,
    ): String? {
        for (child in node.children) {
            val cls = child.className.orEmpty()
            if (!cls.endsWith("Button")) continue
            val cd = child.contentDescription?.trim() ?: continue
            if (cd.equals("more", ignoreCase = true) || cd.startsWith("#")) continue
            val candidate = cleanHandle(cd) ?: continue
            if (rawText.startsWith("$candidate ", ignoreCase = true)) {
                return candidate
            }
        }
        return null
    }

    private fun stripLeadingAuthorPrefix(rawText: String, authorHandle: String?): String {
        if (authorHandle.isNullOrBlank()) return rawText.trim()
        val prefix = "$authorHandle "
        return if (rawText.startsWith(prefix, ignoreCase = true)) {
            rawText.substring(prefix.length).trim()
        } else {
            rawText.trim()
        }
    }

    private fun cleanHandle(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw
            .trim()
            .removePrefix("@")
            .replace(Regex("""[,\s]+Verified$""", RegexOption.IGNORE_CASE), "")
            .trim()
        return cleaned.takeIf { HANDLE_REGEX.matches(it) }
    }

    private fun findFirstNode(
        root: AccessibilityNodeSnapshot,
        predicate: (AccessibilityNodeSnapshot) -> Boolean,
    ): AccessibilityNodeSnapshot? {
        if (predicate(root)) return root
        for (child in root.children) {
            val found = findFirstNode(child, predicate)
            if (found != null) return found
        }
        return null
    }

    private fun collectNodes(
        root: AccessibilityNodeSnapshot,
        out: MutableList<AccessibilityNodeSnapshot>,
        predicate: (AccessibilityNodeSnapshot) -> Boolean,
    ) {
        if (predicate(root)) {
            out.add(root)
        }
        for (child in root.children) {
            collectNodes(child, out, predicate)
        }
    }
}
