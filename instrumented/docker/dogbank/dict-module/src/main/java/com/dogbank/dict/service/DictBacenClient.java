package com.dogbank.dict.service;

import com.dogbank.dict.util.Tags;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;

/**
 * Cliente da API do DICT do Banco Central (dict.bacen.gov.br, simulado). Para a fintech o
 * DICT é caixa-preta: só a chamada HTTP, com os cabeçalhos de participante e EndToEndId.
 */
@Service
public class DictBacenClient {

    private final RestTemplate http;
    private final String url;
    private final String ispbParticipante;

    public DictBacenClient(RestTemplateBuilder builder,
                           @Value("${dict.bacen.url}") String url,
                           @Value("${dict.bacen.timeout-ms:2000}") long timeoutMs,
                           @Value("${dict.ispb-participante:99900001}") String ispbParticipante) {
        this.http = builder
                .setConnectTimeout(Duration.ofMillis(timeoutMs))
                .setReadTimeout(Duration.ofMillis(timeoutMs))
                .build();
        this.url = url;
        this.ispbParticipante = ispbParticipante;
    }

    /** Entrada da chave no DICT, ou vazio se a chave não existe (404). */
    public Optional<Map<String, Object>> buscarEntrada(String chave, String cpfPagador, String endToEndId) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("PI-RequestingParticipant", ispbParticipante);
        headers.set("PI-EndToEndId", endToEndId);
        if (cpfPagador != null && !cpfPagador.isBlank()) {
            headers.set("PI-PayerId", cpfPagador);
        }
        try {
            ResponseEntity<Map<String, Object>> resposta = http.exchange(
                    url + "/api/dict/v2/entries/{chave}", HttpMethod.GET, new HttpEntity<>(headers),
                    new ParameterizedTypeReference<Map<String, Object>>() { }, chave);
            return Optional.ofNullable(resposta.getBody());
        } catch (HttpClientErrorException.NotFound naoEncontrada) {
            return Optional.empty();
        } catch (RestClientException falha) {
            Tags.erro("DICT indisponível: " + falha.getMessage());
            throw new DictIndisponivelException(falha.getMessage(), falha);
        }
    }

    public static class DictIndisponivelException extends RuntimeException {
        public DictIndisponivelException(String mensagem, Throwable causa) {
            super(mensagem, causa);
        }
    }
}
