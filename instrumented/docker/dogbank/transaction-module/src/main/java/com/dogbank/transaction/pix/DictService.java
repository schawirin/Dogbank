package com.dogbank.transaction.pix;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Resolução da chave Pix do recebedor pelo dict-service, o conector da fintech com o DICT do
 * Banco Central. O app já consultou a chave quando o cliente digitou (e mostrou os dados para
 * ele confirmar); aqui o PIX reusa essa consulta pelo EndToEndId. Sem EndToEndId (clientes
 * antigos, load generator), consulta na hora. Sem DICT não há PIX: não existe fallback.
 */
@Service
public class DictService {

    private static final Logger log = LoggerFactory.getLogger(DictService.class);

    @Autowired
    private RestTemplate restTemplate;

    @Value("${dict.service.url:http://dict-service:8095}")
    private String dictServiceUrl;

    public DictEntrada resolverChave(String chave, String cpfPagador, Long contaOrigemId, String endToEndId) {
        Tags.put("dict.fonte", "DICT_BACEN");
        Map<String, Object> consulta = (endToEndId != null && !endToEndId.isBlank())
                ? buscarConsulta(endToEndId)
                : consultarChave(chave, cpfPagador, contaOrigemId);

        String chaveConsultada = String.valueOf(consulta.get("chave"));
        if (!chaveConsultada.trim().equalsIgnoreCase(chave.trim())) {
            throw new DictException("CONSULTA_DICT_DIVERGENTE",
                    "A consulta da chave não corresponde à chave do PIX. Consulte a chave de novo.");
        }
        DictEntrada entrada = new DictEntrada(
                String.valueOf(consulta.get("participante")),
                String.valueOf(consulta.get("ispb")),
                "DICT_BACEN",
                String.valueOf(consulta.get("endToEndId")),
                consulta.get("titular") != null ? String.valueOf(consulta.get("titular")) : null);
        Tags.put("dict.participante", entrada.getParticipante());
        Tags.put("pix.end_to_end_id", entrada.getEndToEndId());
        return entrada;
    }

    /** O cliente já viu os dados da chave: busca a consulta guardada pelo EndToEndId. */
    public Map<String, Object> buscarConsulta(String endToEndId) {
        Tags.put("dict.consulta", "REUSADA");
        try {
            return corpo(restTemplate.getForObject(
                    dictServiceUrl + "/api/dict/consultas/{e2e}", Map.class, endToEndId));
        } catch (HttpClientErrorException.NotFound e) {
            throw new DictException("CONSULTA_DICT_EXPIRADA",
                    "A consulta da chave expirou. Consulte a chave de novo.");
        } catch (RestClientException e) {
            throw indisponivel(e);
        }
    }

    /** PIX sem consulta prévia: consulta a chave agora. */
    public Map<String, Object> consultarChave(String chave, String cpfPagador, Long contaOrigemId) {
        Tags.put("dict.consulta", "NO_PAGAMENTO");
        Map<String, Object> pedido = new HashMap<>();
        pedido.put("chave", chave);
        pedido.put("cpfPagador", cpfPagador);
        pedido.put("contaOrigemId", contaOrigemId);
        try {
            return corpo(restTemplate.postForObject(dictServiceUrl + "/api/dict/consultas", pedido, Map.class));
        } catch (HttpClientErrorException.NotFound e) {
            throw new DictException("CHAVE_PIX_NAO_ENCONTRADA_DICT", "Chave Pix não encontrada no DICT");
        } catch (RestClientException e) {
            throw indisponivel(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> corpo(Map<?, ?> resposta) {
        if (resposta == null) {
            throw new DictException("DICT_INDISPONIVEL", "Resposta vazia do DICT");
        }
        return (Map<String, Object>) resposta;
    }

    private static DictException indisponivel(RestClientException e) {
        String detalhe = e instanceof HttpStatusCodeException
                ? ((HttpStatusCodeException) e).getStatusCode().toString() : e.getClass().getSimpleName();
        log.error("⚠️ [DICT] dict-service não respondeu ({}): {}", detalhe, e.getMessage());
        return new DictException("DICT_INDISPONIVEL",
                "Não foi possível consultar a chave no DICT agora (" + detalhe.toLowerCase(Locale.ROOT) + ")");
    }

    /** Falha na resolução da chave, com o código que vai para métricas e logs. */
    public static class DictException extends RuntimeException {
        private final String codigo;

        public DictException(String codigo, String mensagem) {
            super(mensagem);
            this.codigo = codigo;
        }

        public String getCodigo() {
            return codigo;
        }
    }
}
