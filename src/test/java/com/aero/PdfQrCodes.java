package com.aero;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.NotFoundException;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.lowagie.text.pdf.PRStream;
import com.lowagie.text.pdf.PdfName;
import com.lowagie.text.pdf.PdfObject;
import com.lowagie.text.pdf.PdfReader;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Test helper: decodes the QR codes exactly as they are embedded in a
 * generated PDF (image XObjects → pixels → ZXing), i.e. what a scanner sees
 * on a printed or displayed boarding pass – not a freshly generated PNG.
 */
public final class PdfQrCodes {

    private PdfQrCodes() {}

    /** Text of every QR code image in the PDF, in object order (images without a QR code are skipped). */
    public static List<String> decodeAll(byte[] pdf) throws IOException {
        List<String> out = new ArrayList<>();
        try (PdfReader r = new PdfReader(pdf)) {
            for (int i = 1; i < r.getXrefSize(); i++) {
                PdfObject o = r.getPdfObject(i);
                if (!(o instanceof PRStream s) || !PdfName.IMAGE.equals(s.get(PdfName.SUBTYPE))) continue;
                int w = s.getAsNumber(PdfName.WIDTH).intValue();
                int h = s.getAsNumber(PdfName.HEIGHT).intValue();
                int bpc = s.getAsNumber(PdfName.BITSPERCOMPONENT).intValue();
                PdfObject cs = PdfReader.getPdfObject(s.get(PdfName.COLORSPACE));
                int comps = PdfName.DEVICERGB.equals(cs) ? 3 : 1;
                byte[] px = PdfReader.getStreamBytes(s);
                int rowBytes = (w * comps * bpc + 7) / 8;
                BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        int v = bpc == 1
                                ? (((px[y * rowBytes + x / 8] >> (7 - x % 8)) & 1) == 1 ? 255 : 0)
                                : px[y * rowBytes + x * comps] & 0xff;
                        img.setRGB(x, y, (v << 16) | (v << 8) | v);
                    }
                }
                try {
                    out.add(new MultiFormatReader().decode(new BinaryBitmap(new HybridBinarizer(new BufferedImageLuminanceSource(img))),
                            Map.of(DecodeHintType.POSSIBLE_FORMATS, List.of(BarcodeFormat.QR_CODE),
                                    DecodeHintType.TRY_HARDER, Boolean.TRUE)).getText());
                } catch (NotFoundException e) {
                    // not a QR code image (logo, background)
                }
            }
        }
        return out;
    }
}
