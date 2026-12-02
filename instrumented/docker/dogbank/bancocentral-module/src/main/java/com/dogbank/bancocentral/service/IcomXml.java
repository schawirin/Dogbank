package com.dogbank.bancocentral.service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Leitura das mensagens do SPI e compactação gzip (Manual das Interfaces de Comunicação 1.12,
 * seção 2.1.5: gzip só via Content-Encoding). Sem validação de XSD: só os campos que o conector usa.
 */
public final class IcomXml {

    private IcomXml() {
    }

    /** Campos da pacs.002 com os nomes usados no conector (status = TxSts). */
    public static Map<String, Object> lerPacs002(String xml) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("msg_type", campo(xml, "MsgDefIdr"));
        m.put("biz_msg_idr", campo(xml, "BizMsgIdr"));
        m.put("endToEndId", campo(xml, "OrgnlEndToEndId"));
        m.put("status", campo(xml, "TxSts"));
        m.put("rsn_cd", campo(xml, "Rsn", "Cd"));
        m.put("orgtr", campo(xml, "Orgtr", "Id"));
        m.put("addtl_inf", campo(xml, "AddtlInf"));
        m.put("fctv_intr_bk_sttlm_dt_tm", campo(xml, "FctvIntrBkSttlmDt", "DtTm"));
        m.values().removeIf(v -> v == null);
        return m;
    }

    public static String campo(String xml, String tag) {
        Matcher m = Pattern.compile("<" + tag + "(?:\\s[^>]*)?>([^<]*)</" + tag + ">").matcher(xml);
        return m.find() ? m.group(1).trim() : null;
    }

    public static String campo(String xml, String bloco, String tag) {
        Matcher m = Pattern.compile("<" + bloco + ">(.*?)</" + bloco + ">", Pattern.DOTALL).matcher(xml);
        return m.find() ? campo(m.group(1), tag) : null;
    }

    public static byte[] gzip(String texto) {
        ByteArrayOutputStream saida = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(saida)) {
            gz.write(texto.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return saida.toByteArray();
    }

    public static String gunzip(byte[] dados) throws IOException {
        try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(dados))) {
            return new String(gz.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
