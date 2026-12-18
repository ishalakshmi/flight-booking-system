package com.aero.service;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.GlobalHistogramBinarizer;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.google.zxing.NotFoundException;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import com.google.zxing.qrcode.QRCodeWriter;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** QR code generation (boarding passes) and decoding (boarding verification), using ZXing. */
@Service
public class QrCodeService {

    /** Existing API used by the HTML boarding pass: PNG as Base64, or "" on failure. */
    public String generateQrBase64(String content, int size) {
        try {
            return Base64.getEncoder().encodeToString(generateQrPng(content, size));
        } catch (IllegalStateException e) {
            return "";
        }
    }

    /**
     * PNG bytes of a QR code for {@code content}. Error correction level M
     * (instead of ZXing's default L) keeps printed / photographed passes
     * readable when slightly damaged or blurred.
     */
    public byte[] generateQrPng(String content, int size) {
        try {
            BitMatrix matrix = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size,
                    Map.of(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M, EncodeHintType.MARGIN, 4));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            MatrixToImageWriter.writeToStream(matrix, "PNG", out);
            return out.toByteArray();
        } catch (com.google.zxing.WriterException | IOException e) {
            throw new IllegalStateException("Could not generate QR code", e);
        }
    }

    /**
     * Reads the text of a QR code from an uploaded image (PNG, JPEG, GIF, BMP).
     * Returns empty when the file is not an image or contains no readable QR code.
     */
    public Optional<String> decode(byte[] imageBytes) {
        if (imageBytes == null || imageBytes.length == 0) {
            return Optional.empty();
        }
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(imageBytes));
            if (image == null) {
                return Optional.empty();
            }
            BufferedImageLuminanceSource source = new BufferedImageLuminanceSource(image);
            // ZXing's finder-pattern detector misses a small share of perfectly valid
            // codes (it depends on the content), so several strategies are tried:
            //  1. normal detection (photos, skewed or rotated images)
            //  2. PURE_BARCODE: clean, upright codes such as screenshots and uploads
            //  3. the global-histogram binarizer (uneven lighting)
            List<java.util.function.Supplier<BinaryBitmap>> bitmaps = List.of(
                    () -> new BinaryBitmap(new HybridBinarizer(source)),
                    () -> new BinaryBitmap(new GlobalHistogramBinarizer(source)));
            List<Map<DecodeHintType, Object>> hints = List.of(
                    Map.of(DecodeHintType.TRY_HARDER, Boolean.TRUE),
                    Map.of(DecodeHintType.PURE_BARCODE, Boolean.TRUE));
            for (var bitmap : bitmaps) {
                for (var hint : hints) {
                    try {
                        return Optional.of(new QRCodeReader().decode(bitmap.get(), hint).getText());
                    } catch (NotFoundException | com.google.zxing.ChecksumException | com.google.zxing.FormatException e) {
                        // try the next strategy
                    }
                }
            }
            return Optional.empty();
        } catch (IOException e) {
            return Optional.empty();
        }
    }
}
