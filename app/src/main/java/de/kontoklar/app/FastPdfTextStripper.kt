package de.kontoklar.app

import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.text.PDFTextStripper

/**
 * Caches each page's crop box as primitive floats so LegacyPDFStreamEngine.showGlyph does not
 * call COSFloat/BigDecimal.floatValue() four times per glyph (the main bottleneck on Android 10).
 */
internal class FastPdfTextStripper : PDFTextStripper() {
    override fun processPage(page: PDPage) = super.processPage(CachedBoxPage(page))
}

private class CachedBoxPage(private val delegate: PDPage) : PDPage(delegate.cosObject) {
    private val cachedCropBox by lazy(LazyThreadSafetyMode.NONE) { CachedPageBox(delegate.cropBox) }

    override fun getCropBox(): PDRectangle = cachedCropBox
    override fun getMediaBox(): PDRectangle = delegate.mediaBox
    override fun getResources(): PDResources? = delegate.resources
}

private class CachedPageBox(box: PDRectangle) : PDRectangle(box.cosArray) {
    private val llx = box.lowerLeftX
    private val lly = box.lowerLeftY
    private val urx = box.upperRightX
    private val ury = box.upperRightY
    private val cachedWidth = urx - llx
    private val cachedHeight = ury - lly

    override fun getLowerLeftX(): Float = llx
    override fun getLowerLeftY(): Float = lly
    override fun getUpperRightX(): Float = urx
    override fun getUpperRightY(): Float = ury
    override fun getWidth(): Float = cachedWidth
    override fun getHeight(): Float = cachedHeight
}
