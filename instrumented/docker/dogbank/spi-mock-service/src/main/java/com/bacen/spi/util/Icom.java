package com.bacen.spi.util;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Formatos de resposta do ICOM/SPI conforme o Manual das Interfaces de Comunicação 1.12 e o
 * Catálogo Volume VI 5.12 (docs-internos/fontes-bcb):
 *  - PI-ResourceId: protocolo de armazenamento da mensagem (até 32 caracteres em Base64)
 *  - pacs.002: TxSts ACSC (liquidada, para o pagador) ou RJCT com StsRsnInf (Cd + Orgtr)
 *  - erro de entrada: RFC 7807 em application/problem+xml, com type e title
 *  - entrada: POST /api/v1/in/{ispb}/msgs responde 201 sem corpo; a pacs.002 vai depois para o
 *    conector do PSP (aqui empurrada pelo mock; no ICOM real o PSP lê em /api/v1/out/{ispb}/stream)
 * Códigos de motivo (AM02, AB03, AC03, AC06) seguem o ISO 20022; confirmar na planilha do catálogo.
 */
public final class Icom {

    public static final String ISPB_BCB = "00038166";
    public static final String TIPO_ERRO = "https://icom.pi.rsfn.net.br/api/v1/error/";
    private static final SecureRandom RANDOM = new SecureRandom();

    private Icom() {
    }

    public static String novoResourceId() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    /** BizMsgIdr da mensagem do SPI: "M" + ISPB do emissor + 23 caracteres. */
    public static String novoBizMsgIdr() {
        String chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
        StringBuilder id = new StringBuilder("M").append(ISPB_BCB);
        for (int i = 0; i < 23; i++) {
            id.append(chars.charAt(RANDOM.nextInt(chars.length())));
        }
        return id.toString();
    }

    public static Map<String, Object> pacs002Liquidada(String resourceId, String endToEndId, double valor) {
        Map<String, Object> pix = base(resourceId, endToEndId);
        pix.put("tx_sts", "ACSC");
        pix.put("fctv_intr_bk_sttlm_dt_tm", Instant.now().toString());
        pix.put("intr_bk_sttlm_amt", valor);
        return pix;
    }

    public static Map<String, Object> pacs002Rejeitada(String resourceId, String endToEndId, String codigo,
                                                       String orgtr, String detalhe) {
        Map<String, Object> pix = base(resourceId, endToEndId);
        pix.put("tx_sts", "RJCT");
        pix.put("rsn_cd", codigo);
        pix.put("orgtr", orgtr);
        pix.put("addtl_inf", detalhe);
        return pix;
    }

    /** Corpo RFC 7807 do ICOM: só type e title, como nos exemplos do manual. */
    public static String problemXml(String tipo, String titulo) {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<problem xmlns=\"urn:ietf:rfc:7807\">\n"
                + "  <type>" + TIPO_ERRO + tipo + "</type>\n"
                + "  <title>" + titulo + "</title>\n"
                + "</problem>\n";
    }

    private static Map<String, Object> base(String resourceId, String endToEndId) {
        Map<String, Object> pix = new LinkedHashMap<>();
        pix.put("resource_id", resourceId);
        pix.put("msg_type", "pacs.002");
        pix.put("biz_msg_idr", novoBizMsgIdr());
        pix.put("orgnl_end_to_end_id", endToEndId);
        pix.put("cre_dt_tm", Instant.now().toString());
        return pix;
    }

    // ===== Mensagens em XML (envelope com AppHdr + Document) e compactação gzip (manual ICOM 2.1.5) =====

    /** pacs.002 em XML para o PSP pagador, a partir dos campos padronizados (tx_sts, rsn_cd, orgtr...). */
    public static String pacs002Xml(Map<String, Object> pix, String ispbPagador) {
        String agora = Instant.now().toString();
        String bizMsgIdr = String.valueOf(pix.getOrDefault("biz_msg_idr", novoBizMsgIdr()));
        StringBuilder xml = new StringBuilder(900)
                .append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
                .append("<Envelope xmlns=\"https://www.bcb.gov.br/pi/pacs.002\">")
                .append("<AppHdr><Fr><FIId><FinInstnId><Othr><Id>").append(ISPB_BCB).append("</Id></Othr></FinInstnId></FIId></Fr>")
                .append("<To><FIId><FinInstnId><Othr><Id>").append(ispbPagador).append("</Id></Othr></FinInstnId></FIId></To>")
                .append("<BizMsgIdr>").append(bizMsgIdr).append("</BizMsgIdr>")
                .append("<MsgDefIdr>pacs.002</MsgDefIdr>")
                .append("<CreDt>").append(agora).append("</CreDt></AppHdr>")
                .append("<Document><FIToFIPmtStsRpt><GrpHdr><MsgId>").append(bizMsgIdr).append("</MsgId>")
                .append("<CreDtTm>").append(agora).append("</CreDtTm></GrpHdr>")
                .append("<TxInfAndSts><OrgnlEndToEndId>").append(pix.get("orgnl_end_to_end_id")).append("</OrgnlEndToEndId>")
                .append("<TxSts>").append(pix.get("tx_sts")).append("</TxSts>");
        if ("RJCT".equals(pix.get("tx_sts"))) {
            xml.append("<StsRsnInf><Orgtr><Id><OrgId><Othr><Id>").append(pix.get("orgtr"))
                    .append("</Id></Othr></OrgId></Id></Orgtr><Rsn><Cd>").append(pix.get("rsn_cd"))
                    .append("</Cd></Rsn><AddtlInf>").append(pix.getOrDefault("addtl_inf", "")).append("</AddtlInf></StsRsnInf>");
        } else {
            xml.append("<FctvIntrBkSttlmDt><DtTm>").append(pix.getOrDefault("fctv_intr_bk_sttlm_dt_tm", agora))
                    .append("</DtTm></FctvIntrBkSttlmDt>");
        }
        return xml.append("</TxInfAndSts></FIToFIPmtStsRpt></Document></Envelope>").toString();
    }

    /** Primeiro valor de uma tag XML (o mock não valida XSD; só lê os campos que usa). */
    public static String campo(String xml, String tag) {
        Matcher m = Pattern.compile("<" + tag + "(?:\\s[^>]*)?>([^<]*)</" + tag + ">").matcher(xml);
        return m.find() ? m.group(1).trim() : null;
    }

    /** Valor de uma tag dentro de um bloco (ex.: MmbId dentro de CdtrAgt). */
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
