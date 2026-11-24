import React, { useContext } from 'react';
import { Routes, Route, Navigate, useLocation } from 'react-router-dom';
import { AuthProvider, AuthContext } from './context/AuthContext';
import { BrandThemeProvider } from './theme/BrandThemeContext';

// Layout
import MainLayout from './components/layout/MainLayout';

// Páginas
import LandingPage from './pages/LandingPage';
import LoginPage from './pages/LoginPage';
import PasswordPage from './pages/PasswordPage';
import DashboardPage from './pages/DashboardPage';
import ExtractPage from './pages/ExtractPage';
import CardsPage from './pages/CardsPage';
import InvestmentsPage from './pages/InvestmentsPage';
import LatencyLabPage from './pages/LatencyLabPage';
import BrokerPage from './pages/BrokerPage';
import PixTransferPage from './pages/PixTransferPage';
import PixConfirmPage from './pages/PixConfirmPage';
import PixReceiptPage from './pages/PixReceiptPage';
import NotFoundPage from './pages/NotFoundPage';
import ProfilePage from './pages/ProfilePage';
import EvilDogPage from './pages/EvilDogPage';
import SecurityLabPixDemoPage from './pages/SecurityLabPixDemoPage';
import SecurityLabTrustedReceiverPage from './pages/SecurityLabTrustedReceiverPage';
import Chatbot from './components/Chatbot';

const AppContent = () => {
  const { user } = useContext(AuthContext);
  const location = useLocation();
  const securityLabRoute = location.pathname.startsWith('/security-lab/');

  if (process.env.REACT_APP_LATENCY_LAB_ONLY === 'true') {
    return <Routes><Route path="/broker" element={<BrokerPage />} /><Route path="/latency-lab" element={<LatencyLabPage />} /><Route path="*" element={<Navigate to="/broker" replace />} /></Routes>;
  }

  return (
    <>
      {/* Chatbot - Assistente Virtual com vulnerabilidade de Prompt Injection */}
      {!securityLabRoute && !location.pathname.startsWith('/latency-lab') && <Chatbot accountId={user?.accountId} />}
      <Routes>
        {/* Rotas públicas */}
        <Route path="/" element={<LandingPage />} />
        <Route path="/login" element={<LoginPage />} />
        <Route path="/password" element={<PasswordPage />} />
        <Route path="/latency-lab" element={<LatencyLabPage />} />
        <Route path="/broker" element={<BrokerPage />} />
        <Route path="/security-lab/pix-demo" element={<SecurityLabPixDemoPage />} />
        <Route path="/security-lab/trusted-receiver" element={<SecurityLabTrustedReceiverPage />} />

        {/* Rotas protegidas dentro do MainLayout */}
        <Route path="/dashboard" element={<MainLayout />}>
          <Route index element={<DashboardPage />} />
          <Route path="extrato" element={<ExtractPage />} />
          <Route path="investimentos" element={<InvestmentsPage />} />
          <Route path="cartoes" element={<CardsPage />} />
          <Route path="perfil" element={<ProfilePage />} />
          <Route path="evildog" element={<EvilDogPage />} />

          {/* Fluxo PIX - rotas aninhadas dentro de /dashboard */}
          <Route path="pix" element={<PixTransferPage />} />
          <Route path="pix/confirm" element={<PixConfirmPage />} />
          <Route path="pix/receipt" element={<PixReceiptPage />} />

          {/* Outros */}
          <Route path="*" element={<NotFoundPage />} />
        </Route>

        {/* Rotas alternativas para compatibilidade com navegação direta */}
        <Route path="/pix" element={<Navigate to="/dashboard/pix" replace />} />
        <Route path="/pix/confirm" element={<Navigate to="/dashboard/pix/confirm" replace />} />
        <Route path="/pix/receipt" element={<Navigate to="/dashboard/pix/receipt" replace />} />
        <Route path="/cartoes" element={<Navigate to="/dashboard/cartoes" replace />} />
        <Route path="/investimentos" element={<Navigate to="/dashboard/investimentos" replace />} />
        <Route path="/extrato" element={<Navigate to="/dashboard/extrato" replace />} />
        <Route path="/perfil" element={<Navigate to="/dashboard/perfil" replace />} />
        <Route path="/profile" element={<Navigate to="/dashboard/perfil" replace />} />
        <Route path="/evildog" element={<Navigate to="/dashboard/evildog" replace />} />
      </Routes>
    </>
  );
};

const App = () => (
  <AuthProvider>
    <BrandThemeProvider>
      <AppContent />
    </BrandThemeProvider>
  </AuthProvider>
);

export default App;
