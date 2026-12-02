package com.dogbank.dict.service;

import com.dogbank.dict.util.Tags;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Consulta de chave Pix da fintech: gera o EndToEndId, pergunta ao DICT do Banco Central e
 * guarda o resultado por alguns minutos. O app mostra os dados ao cliente para ele confirmar;
 * o transaction-service busca a mesma consulta pelo EndToEndId na hora do pagamento.
 * O que sai daqui já vem mascarado (documento e conta).
 */
@Service
public class DictConsultaService {

    private static final Logger log = LoggerFactory.getLogger(DictConsultaService.class);
    private static final String PREFIXO = "dict:consulta:";
    private static final String PARTICIPANTE_PROPRIO = "DOG BANK";

    private final DictBacenClient dict;
    private final EndToEndIdService endToEndIds;
    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final Duration validade;

    public DictConsultaService(DictBacenClient dict, EndToEndIdService endToEndIds, StringRedisTemplate redis,
                               ObjectMapper json, @Value("${dict.consulta.ttl-seconds:300}") long ttlSegundos) {
        this.dict = dict;
        this.endToEndIds = endToEndIds;
        this.redis = redis;
        this.json = json;
        this.validade = Duration.ofSeconds(ttlSegundos);
    }

    /** Consulta a chave no DICT. Vazio = chave não existe. */
    public Optional<Map<String, Object>> consultar(String chave, String cpfPagador, Long contaOrigemId) {
        String endToEndId = endToEndIds.gerar();
        Tags.put("dict.chave.tipo", tipoChave(chave));
        Optional<Map<String, Object>> entrada = dict.buscarEntrada(chave.trim(), cpfPagador, endToEndId);
        Tags.put("dict.encontrada", entrada.isPresent());
        if (entrada.isEmpty()) {
            log.warn("🔑 [DICT] Chave não encontrada no DICT (E2E {})", endToEndId);
            return Optional.empty();
        }

        Map<String, Object> e = entrada.get();
        String participante = String.valueOf(e.get("participante"));
        Instant agora = Instant.now();

        Map<String, Object> consulta = new LinkedHashMap<>();
        consulta.put("endToEndId", endToEndId);
        consulta.put("chave", chave.trim());
        consulta.put("tipoChave", e.getOrDefault("tipoChave", tipoChave(chave)));
        consulta.put("titular", e.get("titular"));
        consulta.put("documento", mascararCpf(texto(e.get("documento"))));
        consulta.put("participante", participante);
        consulta.put("ispb", e.get("ispb"));
        consulta.put("agencia", e.get("agencia"));
        consulta.put("conta", mascararConta(texto(e.get("conta"))));
        consulta.put("tipoConta", e.get("tipoConta"));
        consulta.put("mesmoParticipante", PARTICIPANTE_PROPRIO.equalsIgnoreCase(participante));
        consulta.put("contaOrigemId", contaOrigemId);
        consulta.put("consultadaEm", agora.toString());
        consulta.put("expiraEm", agora.plus(validade).toString());

        guardar(endToEndId, consulta);
        Tags.put("dict.participante", participante);
        Tags.put("dict.mesmo_participante", PARTICIPANTE_PROPRIO.equalsIgnoreCase(participante));
        log.info("🔑 [DICT] Chave resolvida para {} (ISPB {}), E2E {}", participante, e.get("ispb"), endToEndId);
        return Optional.of(consulta);
    }

    /** Consulta feita antes, pelo EndToEndId. Vazio = não existe ou expirou. */
    public Optional<Map<String, Object>> buscarConsulta(String endToEndId) {
        Tags.put("pix.end_to_end_id", endToEndId);
        String guardado = redis.opsForValue().get(PREFIXO + endToEndId);
        Tags.put("dict.consulta.encontrada", guardado != null);
        if (guardado == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(json.readValue(guardado, new TypeReference<Map<String, Object>>() { }));
        } catch (JsonProcessingException e) {
            log.error("🔑 [DICT] Consulta {} corrompida no cache: {}", endToEndId, e.getMessage());
            return Optional.empty();
        }
    }

    private void guardar(String endToEndId, Map<String, Object> consulta) {
        try {
            redis.opsForValue().set(PREFIXO + endToEndId, json.writeValueAsString(consulta), validade);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Não foi possível guardar a consulta " + endToEndId, e);
        }
    }

    private static String texto(Object valor) {
        return valor == null ? null : String.valueOf(valor);
    }

    /** 12345678901 → ***.456.789-** (como os apps mostram o CPF do recebedor). */
    static String mascararCpf(String cpf) {
        if (cpf == null) {
            return null;
        }
        String digitos = cpf.replaceAll("\\D", "");
        if (digitos.length() != 11) {
            return "***";
        }
        return "***." + digitos.substring(3, 6) + "." + digitos.substring(6, 9) + "-**";
    }

    /** 0006-5 → ••••-5 */
    static String mascararConta(String conta) {
        if (conta == null || conta.length() < 2) {
            return conta;
        }
        int traco = conta.lastIndexOf('-');
        return traco >= 0 ? "••••" + conta.substring(traco) : "••••" + conta.substring(conta.length() - 1);
    }

    private static String tipoChave(String chave) {
        String c = chave == null ? "" : chave.trim();
        if (c.contains("@")) {
            return "EMAIL";
        }
        if (c.matches("\\d{11}")) {
            return "CPF";
        }
        if (c.matches("\\d{14}")) {
            return "CNPJ";
        }
        if (c.matches("\\+?\\d{10,15}")) {
            return "PHONE";
        }
        return "EVP";
    }
}
