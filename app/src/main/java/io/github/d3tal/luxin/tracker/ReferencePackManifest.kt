package io.github.d3tal.luxin.tracker

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class ReferencePackManifest(
    val schemaVersion: Int = 1,
    val id: String,
    val title: String,
    val mode: String = "layered",
    val layers: List<ReferenceLayer>,
    val indexFile: String? = null,
    val chunks: List<String> = emptyList()
)

@Serializable
data class ReferenceLayer(
    val id: String,
    val name: String,
    val space: String,
    val image: String = "",
    val activeMask: String = "",
    val contextMask: String = "",
    val unitsPerPx: Double,
    val originX: Double,
    val originY: Double,
    val width: Int = 0,
    val height: Int = 0
)

/** Shared by the Android store and JVM-only ZIP tests. Unknown JSON fields are rejected. */
internal object ReferencePackRules {
    const val MANIFEST = "manifest.json"
    const val MAX_MANIFEST_BYTES = 1024 * 1024
    const val MAX_ENTRIES = 512
    const val MAX_BYTES = 256L * 1024 * 1024
    const val MAX_LAYER_PIXELS = 4_000_000L
    const val MAX_TOTAL_PIXELS = 32_000_000L
    const val MAX_V2_LAYERS = 1024
    const val MAX_V2_CHUNKS = 500
    private val indexMagic = "LXNV2IDX".toByteArray(Charsets.US_ASCII)
    private val chunkMagic = "LXNV2CHK".toByteArray(Charsets.US_ASCII)
    private val filename = Regex("[a-zA-Z0-9_.-]{1,128}")
    private val json = Json { ignoreUnknownKeys = false }

    fun safeFilename(value: String): Boolean =
        filename.matches(value) && !value.contains("..") && value != "."

    private fun text(value: String, max: Int) {
        require(value.isNotBlank() && value.length <= max && value.none { it.isISOControl() }) {
            "Invalid or oversized manifest text"
        }
    }

    fun decode(bytes: ByteArray): ReferencePackManifest {
        require(bytes.size <= MAX_MANIFEST_BYTES) { "Manifest too large" }
        return json.decodeFromString(ReferencePackManifest.serializer(), bytes.toString(Charsets.UTF_8))
            .also(::validate)
    }

    fun encode(manifest: ReferencePackManifest): ByteArray =
        json.encodeToString(ReferencePackManifest.serializer(), manifest).toByteArray(Charsets.UTF_8)

    fun validate(manifest: ReferencePackManifest) {
        require(manifest.schemaVersion == 1 || manifest.schemaVersion == 2) { "Unsupported reference pack schema" }
        text(manifest.id, 128)
        text(manifest.title, 256)
        require(manifest.mode == "layered" || manifest.mode == "position_only" || manifest.mode == "composite") { "Unsupported mode" }
        val maxLayers = if (manifest.schemaVersion == 2) MAX_V2_LAYERS else 24
        require(manifest.layers.size in 1..maxLayers) { "Expected 1..$maxLayers layers" }
        require(manifest.layers.map { it.space to it.id }.toSet().size == manifest.layers.size) {
            "Duplicate (space, id)"
        }
        if (manifest.schemaVersion == 1) {
            require(manifest.indexFile == null && manifest.chunks.isEmpty()) {
                "Binary index/chunks are only supported in schemaVersion 2"
            }
            for (layer in manifest.layers) {
                text(layer.id, 128)
                text(layer.space, 128)
                text(layer.name, 256)
                require(layer.unitsPerPx.isFinite() && layer.unitsPerPx > 0) { "Invalid unitsPerPx" }
                require(layer.originX.isFinite() && layer.originY.isFinite()) { "Invalid origin" }
                for (name in listOf(layer.image, layer.activeMask, layer.contextMask)) {
                    require(safeFilename(name) && name != MANIFEST && name.endsWith(".png", ignoreCase = true)) {
                        "Expected a simple PNG filename"
                    }
                }
            }
        } else {
            val idx = requireNotNull(manifest.indexFile) { "Missing v2 indexFile" }
            require(safeFilename(idx) && idx != MANIFEST && idx.endsWith(".bin", ignoreCase = true)) {
                "Expected a simple .bin indexFile"
            }
            require(manifest.chunks.size in 1..MAX_V2_CHUNKS) { "Expected 1..$MAX_V2_CHUNKS chunks" }
            require(manifest.chunks.toSet().size == manifest.chunks.size) { "Duplicate chunk filename" }
            for (chunk in manifest.chunks) {
                require(safeFilename(chunk) && chunk != MANIFEST && chunk != idx && chunk.endsWith(".bin", ignoreCase = true)) {
                    "Expected a simple .bin chunk filename"
                }
            }
            for (layer in manifest.layers) {
                text(layer.id, 128)
                text(layer.space, 128)
                text(layer.name, 256)
                require(layer.unitsPerPx.isFinite() && layer.unitsPerPx > 0) { "Invalid unitsPerPx" }
                require(layer.originX.isFinite() && layer.originY.isFinite()) { "Invalid origin" }
                require(layer.width in 1..16384 && layer.height in 1..16384) { "Invalid v2 layer dimensions" }
                require(layer.image.isEmpty() && layer.activeMask.isEmpty() && layer.contextMask.isEmpty()) {
                    "Unexpected PNG filenames in schemaVersion 2 layer"
                }
            }
        }
    }

    fun filenames(manifest: ReferencePackManifest): Set<String> = buildSet {
        add(MANIFEST)
        if (manifest.schemaVersion == 2) {
            manifest.indexFile?.let(::add)
            addAll(manifest.chunks)
        } else {
            manifest.layers.forEach { add(it.image); add(it.activeMask); add(it.contextMask) }
        }
    }

    fun validateDimensions(manifest: ReferencePackManifest, dimensions: (String) -> Pair<Int, Int>) {
        if (manifest.schemaVersion != 1) return
        val sizes = filenames(manifest).filter { it != MANIFEST }.associateWith(dimensions)
        var total = 0L
        for (layer in manifest.layers) {
            val size = sizes.getValue(layer.image)
            val (width, height) = size
            val pixels = width.toLong() * height
            require(width in 1..4096 && height in 1..4096 && pixels <= MAX_LAYER_PIXELS) {
                "PNG dimensions exceed layer limits"
            }
            require(sizes.getValue(layer.activeMask) == size && sizes.getValue(layer.contextMask) == size) {
                "Image and masks must have identical dimensions"
            }
            total += pixels
            require(total <= MAX_TOTAL_PIXELS) { "Total layer pixels exceeded" }
        }
    }

    fun validateBinaryHeaders(manifest: ReferencePackManifest, header8: (String) -> ByteArray) {
        if (manifest.schemaVersion != 2) return
        val idx = requireNotNull(manifest.indexFile) { "Missing v2 indexFile" }
        require(header8(idx).contentEquals(indexMagic)) { "Invalid Pack v2 index magic" }
        for (chunk in manifest.chunks) {
            require(header8(chunk).contentEquals(chunkMagic)) { "Invalid Pack v2 chunk magic: $chunk" }
        }
    }
}
