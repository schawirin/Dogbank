// src/services/pixService.js
import { transactionApi, bancoCentralApi, dictApi } from './api';
import authService from './authService';
import { trackProductAction } from '../utils/productAnalytics';

/**
 * Serviço central com todas as operações relacionadas a PIX
 */
const pixService = {
  /**
   * Consulta a chave Pix no DICT (pelo dict-service da fintech) assim que o cliente digita.
   * Devolve os dados do recebedor para a confirmação e o EndToEndId da consulta, que vai
   * junto no pagamento.
   * @param {string} pixKey
   * @returns {Promise<{valid: boolean, user?: object, endToEndId?: string, error?: string}>}
   */
  async validatePixKey(pixKey) {
    const pixKeyType = pixKey.includes('@') ? 'email' : 'other';
    try {
      const { data } = await dictApi.post('/consultas', {
        chave: pixKey,
        cpfPagador: authService.getCpf() || undefined,
        contaOrigemId: Number(localStorage.getItem('accountId')) || undefined,
      });
      trackProductAction('dogbank.pix.key.validated', {
        pix_key_type: pixKeyType,
        receiver_name: data.titular,
        receiver_bank: data.participante,
        end_to_end_id: data.endToEndId,
      });
      return {
        valid: true,
        endToEndId: data.endToEndId,
        user: {
          nome: data.titular,
          banco: data.participante,
          documento: data.documento,
          agencia: data.agencia,
          conta: data.conta,
          ispb: data.ispb,
          endToEndId: data.endToEndId,
        },
        status: 'FOUND',
      };
    } catch (error) {
      const status = error.response?.status;
      if (status === 404 || status === 503) {
        trackProductAction('dogbank.pix.key.validation_failed', {
          reason: status === 404 ? 'not_found' : 'dict_unavailable',
          status_code: status,
          pix_key_type: pixKeyType,
        });
        return {
          valid: false,
          error: status === 404
            ? 'Chave Pix não encontrada. Confira a chave e tente de novo.'
            : 'Não foi possível consultar a chave agora. Tente de novo em instantes.',
        };
      }
      console.error('❌ Erro ao consultar a chave no DICT:', error.response?.data || error.message || error);
      trackProductAction('dogbank.pix.key.validation_failed', {
        reason: 'service_error',
        status_code: status,
        error_message: error.message,
        pix_key_type: pixKeyType,
      });
      throw error;
    }
  },

  /**
   * Executa a transferência PIX: autentica senha, valida no Banco Central e dispara a transação
   * O timeout do Banco Central acontece AQUI, não na validação da chave
   * @param {{ pixKey: string, amount: number, description?: string, password: string, sourceAccountId: number, endToEndId?: string }}
   * @returns {Promise<Object>} recibo completo
   */
  async executePix({ pixKey, amount, description = '', password, sourceAccountId, endToEndId }) {
    console.log('🔄 Iniciando execução PIX:', { pixKey, amount, description, sourceAccountId });
    trackProductAction('dogbank.pix.execution.started', {
      amount,
      source_account_id: sourceAccountId,
      pix_key_type: pixKey?.includes('@') ? 'email' : 'other',
    });
    
    if (!pixKey) {
      throw new Error('Chave PIX não informada');
    }
    if (!password) {
      throw new Error('Senha bancária não informada');
    }

    // 1) Autentica usuário com senha
    const cpf = authService.getCpf();
    if (!cpf) {
      throw new Error('CPF não encontrado na sessão');
    }
    
    console.log('🔐 Autenticando usuário:', cpf);
    await authService.login(cpf, password);

    // 2) Validação da transação junto ao Banco Central (AQUI pode dar timeout!)
    console.log('🏦 Validando transação no Banco Central...');
    console.log('💰 Valor da transação:', amount);
    
    try {
      const bcResponse = await bancoCentralApi.post('/pix/validate', { pixKey, amount });
      console.log('✅ Resposta do Banco Central:', bcResponse.data);
      
      if (bcResponse.data.status !== 'APPROVED') {
        const errorMsg = bcResponse.data.error || 'Transação não aprovada pelo Banco Central';
        console.error('❌ Banco Central rejeitou:', errorMsg);
        trackProductAction('dogbank.pix.banco_central.rejected', {
          amount,
          source_account_id: sourceAccountId,
          status: bcResponse.data.status,
          error_message: errorMsg,
        });
        throw new Error(errorMsg);
      }
      trackProductAction('dogbank.pix.banco_central.approved', {
        amount,
        source_account_id: sourceAccountId,
      });
    } catch (bcError) {
      console.error('❌ Erro do Banco Central:', bcError);
      trackProductAction('dogbank.pix.banco_central.failed', {
        amount,
        source_account_id: sourceAccountId,
        status_code: bcError.response?.status,
        error_code: bcError.code,
        error_message: bcError.message,
      });
      
      // Verifica se é timeout
      if (bcError.code === 'ECONNABORTED' || bcError.response?.status === 408) {
        throw new Error('Não foi possível realizar o PIX. O Banco Central não respondeu a tempo. Tente novamente mais tarde.');
      }
      
      // Verifica se é erro de resposta do BC
      if (bcError.response?.data?.error) {
        throw new Error(bcError.response.data.error);
      }
      
      // Se o erro já tem mensagem, propaga
      if (bcError.message && !bcError.message.includes('status code')) {
        throw bcError;
      }
      
      throw new Error('Não foi possível realizar o PIX. Tente novamente mais tarde.');
    }

    // 3) Envio para o serviço de transações
    const payload = {
      accountOriginId: sourceAccountId,
      pixKeyDestination: pixKey,
      amount,
      description,
      password,
      // EndToEndId da consulta ao DICT: o pagamento reusa os dados que o cliente confirmou
      endToEndId
    };

    try {
      // DEBUG: Verificar URL completa
      const fullUrl = transactionApi.defaults.baseURL + '/pix';
      console.log('🔍 URL completa do PIX:', fullUrl);
      console.log('🔍 BaseURL do transactionApi:', transactionApi.defaults.baseURL);
      console.log('🔍 Payload do PIX:', payload);
      
      const { data } = await transactionApi.post('/pix', payload);
      
      console.log('✅ PIX executado com sucesso:', data);
      trackProductAction('dogbank.pix.execution.completed', {
        amount,
        source_account_id: sourceAccountId,
        transaction_id: data?.id || data?.transactionId,
      });
      return data;
    } catch (error) {
      console.error('❌ Erro detalhado PIX:', {
        message: error.message,
        url: error.config?.url,
        baseURL: error.config?.baseURL,
        fullURL: `${error.config?.baseURL || ''}${error.config?.url || ''}`,
        status: error.response?.status,
        responseData: error.response?.data
      });
      trackProductAction('dogbank.pix.execution.failed', {
        amount,
        source_account_id: sourceAccountId,
        status_code: error.response?.status,
        error_message: error.message,
      });
      throw error;
    }
  },

  /**
   * Retorna histórico de transações de uma conta
   * @param {number} accountId
   * @returns {Promise<Array>} lista de transações
   */
  async getTransactionHistory(accountId) {
    try {
      // DEBUG: Verificar URL completa
      const fullUrl = transactionApi.defaults.baseURL + `/account/${accountId}`;
      console.log('🔍 URL completa da requisição de histórico:', fullUrl);
      console.log('🔍 BaseURL do transactionApi:', transactionApi.defaults.baseURL);
      console.log('🔍 URL atual da página:', window.location.href);
      console.log('🔍 AccountId:', accountId);
      
      const { data } = await transactionApi.get(`/account/${accountId}`);
      
      console.log('✅ Histórico de transações obtido:', data);
      
      // Transforma os dados para o formato esperado pelo frontend
      const transformedData = data.map(tx => {
        // Determina se é enviado ou recebido baseado no accountOriginId
        const isEnviado = tx.accountOriginId === accountId;
        
        return {
          id: tx.id,
          tipo: isEnviado ? 'enviado' : 'recebido',
          valor: tx.amount,
          amount: tx.amount,
          data: tx.completedAt || tx.startedAt || tx.date,
          createdAt: tx.startedAt,
          completedAt: tx.completedAt,
          destinatario: tx.receiverName,
          receiverName: tx.receiverName,
          origem: tx.senderName,
          senderName: tx.senderName,
          descricao: tx.description,
          description: tx.description,
          pixKey: tx.pixKeyDestination,
          receiverBank: tx.receiverBank,
          senderBank: tx.senderBankCode
        };
      });
      
      console.log('✅ Transações transformadas:', transformedData);
      return transformedData;
    } catch (error) {
      console.error('❌ Erro detalhado ao buscar histórico:', {
        message: error.message,
        url: error.config?.url,
        baseURL: error.config?.baseURL,
        fullURL: `${error.config?.baseURL || ''}${error.config?.url || ''}`,
        status: error.response?.status,
        responseData: error.response?.data
      });
      throw error;
    }
  }
};

export default pixService;
