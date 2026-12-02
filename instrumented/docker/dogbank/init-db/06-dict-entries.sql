-- =============================================================================
-- "Base do Banco Central" para o mock do DICT (dict.bacen.gov.br)
-- =============================================================================
-- Na demo todos os bancos moram no mesmo Postgres. A fintech nunca lê esta view:
-- quem lê é o mock do DICT, no papel do Banco Central. O dict-service do DogBank
-- só fala com a API do DICT.
CREATE OR REPLACE VIEW dict_entries AS
SELECT lower(u.chave_pix)  AS chave,
       u.nome              AS titular,
       u.cpf               AS documento,
       c.banco             AS participante,
       '0001'::varchar     AS agencia,
       c.numero_conta      AS conta,
       'CACC'::varchar     AS tipo_conta,
       u.criado_em         AS criada_em
FROM usuarios u
JOIN contas c ON c.usuario_id = u.id
WHERE u.chave_pix IS NOT NULL;
