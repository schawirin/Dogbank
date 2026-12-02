package com.bacen.spi.service;

import com.bacen.spi.util.Latencia;
import com.bacen.spi.util.Participantes;
import com.bacen.spi.util.Tags;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Papel DICT (Diretório de Identificadores de Contas Transacionais) do mock do Banco
 * Central: resolve uma chave Pix nos dados da conta (participante/ISPB, agência, conta,
 * titular). Caixa-preta para a fintech: ela só enxerga a API.
 *
 * A "base do Banco Central" da demo é a view dict_entries no Postgres (DICT_DB_URL); sem
 * banco configurado, usa a lista fixa dos usuários de teste. Chave inexistente = vazio (404).
 */
@Service
public class DictService {

    private static final Logger log = LoggerFactory.getLogger(DictService.class);

    private static final String CONSULTA =
            "SELECT chave, titular, documento, participante, agencia, conta, tipo_conta, criada_em "
                    + "FROM dict_entries WHERE chave = ?";

    /** chave -> {participante, agência, conta, titular} (só sem banco configurado) */
    private static final Map<String, String[]> ENTRADAS_FIXAS = new HashMap<>();

    static {
        ENTRADAS_FIXAS.put("vitoria.itadori@dogbank.com", new String[]{"DOG BANK", "0001", "0001-9", "Vitoria Itadori"});
        ENTRADAS_FIXAS.put("pedro.silva@dogbank.com", new String[]{"BearBank", "0001", "0002-1", "Pedro Silva"});
        ENTRADAS_FIXAS.put("joao.santos@dogbank.com", new String[]{"CatBank", "0001", "0003-2", "Joao Santos"});
        ENTRADAS_FIXAS.put("emiliano.costa@dogbank.com", new String[]{"BatBank", "0001", "0004-3", "Emiliano Costa"});
        ENTRADAS_FIXAS.put("eliane.oliveira@dogbank.com", new String[]{"FoxBank", "0001", "0005-4", "Eliane Oliveira"});
        ENTRADAS_FIXAS.put("patricia.souza@dogbank.com", new String[]{"WolfBank", "0001", "0006-5", "Patricia Souza"});
        ENTRADAS_FIXAS.put("renato.almeida@dogbank.com", new String[]{"DOG BANK", "0001", "0007-6", "Renato Almeida"});
        ENTRADAS_FIXAS.put("teste@dogbank.com", new String[]{"DOG BANK", "0001", "0008-7", "Usuario Teste"});
    }

    private final JdbcTemplate jdbc;

    public DictService(@Value("${dict.db.url:}") String url,
                       @Value("${dict.db.username:dogbank}") String usuario,
                       @Value("${dict.db.password:dog1234}") String senha) {
        if (url == null || url.isBlank()) {
            this.jdbc = null;
        } else {
            DriverManagerDataSource ds = new DriverManagerDataSource(url, usuario, senha);
            ds.setDriverClassName("org.postgresql.Driver");
            this.jdbc = new JdbcTemplate(ds);
        }
    }

    public Optional<Map<String, Object>> consultar(String chave, String ispbSolicitante, String endToEndId) {
        Latencia.entre(20, 60);
        String normalizada = chave == null ? "" : chave.trim().toLowerCase(Locale.ROOT);
        Tags.put("dict.chave.tipo", tipoChave(normalizada));
        Tags.put("dict.base", jdbc != null ? "POSTGRES" : "LISTA_FIXA");
        Tags.put("dict.ispb_solicitante", ispbSolicitante);
        Tags.put("pix.end_to_end_id", endToEndId);

        Optional<Map<String, Object>> entrada = jdbc != null ? daBase(normalizada) : daLista(normalizada);
        Tags.put("dict.encontrada", entrada.isPresent());
        if (entrada.isEmpty()) {
            log.warn("📒 [DICT] Chave {} não encontrada (solicitante {}, E2E {})",
                    tipoChave(normalizada), ispbSolicitante, endToEndId);
            return entrada;
        }
        Map<String, Object> e = entrada.get();
        e.put("chave", chave);
        e.put("tipoChave", tipoChave(normalizada));
        e.put("ispb", Participantes.ispb(String.valueOf(e.get("participante"))));
        Tags.put("dict.participante", String.valueOf(e.get("participante")));
        Tags.put("dict.ispb", String.valueOf(e.get("ispb")));
        log.info("📒 [DICT] Chave {} resolvida para {} (ISPB {}, E2E {})",
                e.get("tipoChave"), e.get("participante"), e.get("ispb"), endToEndId);
        return entrada;
    }

    private Optional<Map<String, Object>> daBase(String chave) {
        List<Map<String, Object>> linhas = jdbc.query(CONSULTA, (rs, i) -> {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("titular", rs.getString("titular"));
            e.put("documento", rs.getString("documento"));
            e.put("participante", rs.getString("participante"));
            e.put("agencia", rs.getString("agencia"));
            e.put("conta", rs.getString("conta"));
            e.put("tipoConta", rs.getString("tipo_conta"));
            e.put("criadaEm", rs.getTimestamp("criada_em") != null
                    ? rs.getTimestamp("criada_em").toInstant().toString() : null);
            return e;
        }, chave);
        return linhas.stream().findFirst();
    }

    private Optional<Map<String, Object>> daLista(String chave) {
        String[] dados = ENTRADAS_FIXAS.get(chave);
        if (dados == null) {
            return Optional.empty();
        }
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("titular", dados[3]);
        e.put("documento", null);
        e.put("participante", dados[0]);
        e.put("agencia", dados[1]);
        e.put("conta", dados[2]);
        e.put("tipoConta", "CACC");
        return Optional.of(e);
    }

    private static String tipoChave(String chave) {
        if (chave.contains("@")) {
            return "EMAIL";
        }
        if (chave.matches("\\d{11}")) {
            return "CPF";
        }
        if (chave.matches("\\d{14}")) {
            return "CNPJ";
        }
        if (chave.matches("\\+?\\d{10,15}")) {
            return "PHONE";
        }
        return "EVP";
    }
}
