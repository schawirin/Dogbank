package com.dogbank.dict.service;

import com.dogbank.dict.util.Tags;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ThreadLocalRandom;

/**
 * EndToEndId do PIX, gerado pelo PSP pagador já na consulta ao DICT: "E" + ISPB do pagador
 * + data e hora (UTC, aaaaMMddHHmm) + 11 caracteres alfanuméricos, 32 no total. O mesmo id
 * vai no cabeçalho da consulta e depois no pagamento, costurando os dois.
 */
@Service
public class EndToEndIdService {

    private static final DateTimeFormatter DATA_HORA = DateTimeFormatter.ofPattern("yyyyMMddHHmm");
    private static final char[] ALFABETO = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789".toCharArray();

    private final String ispb;

    public EndToEndIdService(@Value("${dict.ispb-participante:99900001}") String ispb) {
        this.ispb = ispb;
    }

    public String gerar() {
        StringBuilder id = new StringBuilder(32)
                .append('E')
                .append(ispb)
                .append(LocalDateTime.now(ZoneOffset.UTC).format(DATA_HORA));
        ThreadLocalRandom aleatorio = ThreadLocalRandom.current();
        for (int i = 0; i < 11; i++) {
            id.append(ALFABETO[aleatorio.nextInt(ALFABETO.length)]);
        }
        String endToEndId = id.toString();
        Tags.put("pix.end_to_end_id", endToEndId);
        return endToEndId;
    }
}
