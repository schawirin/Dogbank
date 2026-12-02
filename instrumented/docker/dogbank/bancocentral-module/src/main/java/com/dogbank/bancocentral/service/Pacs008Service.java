package com.dogbank.bancocentral.service;

import com.dogbank.bancocentral.util.Latencia;
import com.dogbank.bancocentral.util.Tags;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Conector da fintech com o Banco Central: monta a pacs.008 (ISO 20022) e assina a
 * mensagem antes de mandá-la pela RSFN/ICOM. Versão simplificada, com os campos que o
 * Anexo V do Manual de Padrões para Iniciação do Pix mapeia (EndToEndId, valor,
 * chave do recebedor em CdtrAcct.Prxy.Id, ISPBs do pagador e do recebedor).
 */
@Service
public class Pacs008Service {

    private static final Logger log = LoggerFactory.getLogger(Pacs008Service.class);

    /** ISPB fictício do DogBank (prefixo 999 para não coincidir com instituições reais). */
    public static final String ISPB_DOGBANK = "99900001";

    private static final DateTimeFormatter DATA_HORA_E2E = DateTimeFormatter.ofPattern("yyyyMMddHHmm");
    private static final char[] ALFABETO = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789".toCharArray();

    private final byte[] chaveAssinatura;

    public Pacs008Service(@Value("${icom.chave-assinatura:dogbank-demo-hsm}") String chaveAssinatura) {
        this.chaveAssinatura = chaveAssinatura.getBytes(StandardCharsets.UTF_8);
    }

    /** EndToEndId para chamadas que não trouxeram um (ex.: reprocessamento pelo pix-worker). */
    public static String novoEndToEndId() {
        StringBuilder id = new StringBuilder(32)
                .append('E')
                .append(ISPB_DOGBANK)
                .append(LocalDateTime.now(ZoneOffset.UTC).format(DATA_HORA_E2E));
        ThreadLocalRandom aleatorio = ThreadLocalRandom.current();
        for (int i = 0; i < 11; i++) {
            id.append(ALFABETO[aleatorio.nextInt(ALFABETO.length)]);
        }
        return id.toString();
    }

    public String montarPacs008(String endToEndId, String chave, double valor, String ispbRecebedor) {
        Latencia.entre(5, 15);
        String agora = DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(OffsetDateTime.now(ZoneOffset.UTC));
        String valorFormatado = String.format(Locale.ROOT, "%.2f", valor);

        StringBuilder xml = new StringBuilder(640)
                .append("<Document xmlns=\"urn:iso:std:iso:20022:tech:xsd:pacs.008\">")
                .append("<FIToFICstmrCdtTrf><GrpHdr>")
                .append("<MsgId>M").append(ISPB_DOGBANK).append(System.currentTimeMillis()).append("</MsgId>")
                .append("<CreDtTm>").append(agora).append("</CreDtTm>")
                .append("<NbOfTxs>1</NbOfTxs><SttlmInf><SttlmMtd>CLRG</SttlmMtd></SttlmInf></GrpHdr>")
                .append("<CdtTrfTxInf><PmtId><EndToEndId>").append(endToEndId).append("</EndToEndId></PmtId>")
                .append("<IntrBkSttlmAmt Ccy=\"BRL\">").append(valorFormatado).append("</IntrBkSttlmAmt>")
                .append("<DbtrAgt><FinInstnId><ClrSysMmbId><MmbId>").append(ISPB_DOGBANK)
                .append("</MmbId></ClrSysMmbId></FinInstnId></DbtrAgt>")
                .append("<CdtrAgt><FinInstnId><ClrSysMmbId><MmbId>").append(ispbRecebedor)
                .append("</MmbId></ClrSysMmbId></FinInstnId></CdtrAgt>")
                .append("<CdtrAcct><Prxy><Id>").append(escaparXml(chave)).append("</Id></Prxy></CdtrAcct>")
                .append("<Purp><Cd>IPAY</Cd></Purp>")
                .append("</CdtTrfTxInf></FIToFICstmrCdtTrf></Document>");

        Tags.put("pix.end_to_end_id", endToEndId);
        Tags.put("iso20022.mensagem", "pacs.008");
        Tags.put("iso20022.tamanho_bytes", (long) xml.length());
        log.info("🧾 [ICOM] pacs.008 montada (E2E {}, {} bytes)", endToEndId, xml.length());
        return xml.toString();
    }

    /**
     * Envelope da mensagem para o ICOM: Business Application Header (AppHdr, head.001) com
     * remetente, destinatário (Banco Central, ISPB 00038166), BizMsgIdr e a assinatura, mais o
     * Document da pacs.008. O formato exato está nos XSDs do Catálogo de Mensagens do SPI.
     */
    public String envelopar(String documentoPacs008, String assinatura) {
        String agora = DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(OffsetDateTime.now(ZoneOffset.UTC));
        String bizMsgIdr = "M" + ISPB_DOGBANK + System.currentTimeMillis();
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<Envelope xmlns=\"https://www.bcb.gov.br/pi/pacs.008\">"
                + "<AppHdr><Fr><FIId><FinInstnId><Othr><Id>" + ISPB_DOGBANK + "</Id></Othr></FinInstnId></FIId></Fr>"
                + "<To><FIId><FinInstnId><Othr><Id>00038166</Id></Othr></FinInstnId></FIId></To>"
                + "<BizMsgIdr>" + bizMsgIdr + "</BizMsgIdr><MsgDefIdr>pacs.008</MsgDefIdr>"
                + "<CreDt>" + agora + "</CreDt><Sgntr>" + assinatura + "</Sgntr></AppHdr>"
                + documentoPacs008 + "</Envelope>";
    }

    /** Assina a mensagem antes de mandá-la pela RSFN (aqui, um HMAC no lugar do HSM). */
    public String assinarMensagem(String xml) {
        Latencia.entre(10, 20);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(chaveAssinatura, "HmacSHA256"));
            String assinatura = Base64.getEncoder().encodeToString(mac.doFinal(xml.getBytes(StandardCharsets.UTF_8)));
            Tags.put("iso20022.assinatura", "HMAC-SHA256");
            return assinatura;
        } catch (GeneralSecurityException e) {
            log.warn("⚠️ [ICOM] Falha ao assinar a pacs.008: {}", e.getMessage());
            return "";
        }
    }

    private static String escaparXml(String texto) {
        if (texto == null) {
            return "";
        }
        return texto.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
