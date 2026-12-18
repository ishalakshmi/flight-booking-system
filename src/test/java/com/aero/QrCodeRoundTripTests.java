package com.aero;

import com.aero.service.QrCodeService;
import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every boarding-pass QR code the app generates must be readable by the
 * app's own gate verification. Tokens are random, so this checks many of them
 * at the sizes the app produces (HTML pass 200 px, PDF 360 px) and in between.
 */
class QrCodeRoundTripTests {

    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final String HEX = "0123456789ABCDEF";

    private static String random(SecureRandom r, String alphabet, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(alphabet.charAt(r.nextInt(alphabet.length())));
        return sb.toString();
    }

    @Test
    void everyGeneratedBoardingPassQrCodeCanBeDecoded() {
        QrCodeService qr = new QrCodeService();
        SecureRandom r = new SecureRandom();
        List<String> failures = new ArrayList<>();
        int checked = 0;
        for (int i = 0; i < 400; i++) {
            String token = "AERO-BP-AERO" + random(r, ALPHABET, 6) + "-" + random(r, HEX, 8);
            for (int size : new int[]{200, 300, 360}) {
                checked++;
                if (!qr.decode(qr.generateQrPng(token, size)).filter(token::equals).isPresent()) {
                    failures.add(token + " @" + size);
                }
            }
        }
        assertThat(failures).as("%d of %d generated QR codes could not be decoded", failures.size(), checked).isEmpty();
    }
}
