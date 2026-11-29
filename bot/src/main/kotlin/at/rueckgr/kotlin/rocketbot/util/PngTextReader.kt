package at.rueckgr.kotlin.rocketbot.util

import java.nio.file.Path
import javax.imageio.ImageIO
import javax.imageio.metadata.IIOMetadataFormatImpl
import javax.imageio.metadata.IIOMetadataNode
import javax.imageio.stream.FileImageInputStream

internal object PngTextReader {
    fun forEachText(path: Path, onText: (keyword: String, text: String) -> Unit) {
        FileImageInputStream(path.toFile()).use { input ->
            val reader = ImageIO.getImageReadersByFormatName("png").next()
            try {
                if (!reader.originatingProvider.canDecodeInput(input)) {
                    return
                }
                reader.setInput(input, false, false)
                val metadata = reader.getImageMetadata(0)
                val root = metadata.getAsTree(IIOMetadataFormatImpl.standardMetadataFormatName) as IIOMetadataNode
                val entries = root.getElementsByTagName("TextEntry")
                for (index in 0 until entries.length) {
                    val entry = entries.item(index) as IIOMetadataNode
                    onText(entry.getAttribute("keyword"), entry.getAttribute("value"))
                }
            }
            finally {
                reader.dispose()
            }
        }
    }
}
