import React from 'react';

// Anima a entrada das telas internas do dashboard (as páginas públicas têm fundo escuro próprio,
// que apareceria desbotado se o wrapper fizesse fade). `routeKey` remonta o wrapper a cada navegação,
// reiniciando a animação CSS `page-enter` (styles/tailwind.css).
const PageTransition = ({ routeKey, className = '', children }) => (
  <div key={routeKey} className={`page-enter ${className}`.trim()}>
    {children}
  </div>
);

export default PageTransition;
