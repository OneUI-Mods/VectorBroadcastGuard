# Vector Broadcast Guard

[![GitHub stars](https://img.shields.io/github/stars/OneUI-Mods/VectorBroadcastGuard?style=flat-square&color=e0a500)](https://github.com/OneUI-Mods/VectorBroadcastGuard/stargazers)
[![GitHub release downloads](https://img.shields.io/github/downloads/OneUI-Mods/VectorBroadcastGuard/total?style=flat-square&color=007ec6)](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases)
[![GitHub release](https://img.shields.io/github/v/release/OneUI-Mods/VectorBroadcastGuard?style=flat-square&color=2da44e)](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases/latest)

[日本語](../README.md) | [English](../README.en.md) | [한국어](README.ko.md) | [简体中文](README.zh-CN.md) | [繁體中文](README.zh-TW.md) | [Русский](README.ru.md) | **Português (Brasil)** | [Bahasa Indonesia](README.id.md) | [Türkçe](README.tr.md) | [Español](README.es.md)

O Vector Broadcast Guard é um módulo libxposed headless (sem interface) para o Vector oficial. Ele não possui ícone no inicializador nem interface de aplicativo; atua em segundo plano limpando registros obsoletos de broadcast receivers e mantendo os APKs de módulos visíveis para o daemon do Vector após instalações incrementais via ADB. O Vector em si não é modificado.

## Principais recursos

- **Limpeza de receivers** — quando um receiver do Vector se desconecta, o Guard remove o registro obsoleto no Android, evitando exceções no processo do sistema ao entregar broadcasts a receivers desconectados durante instalações ou atualizações de apps.
- **Espelhamento e verificação de APK** — um observador do lado do sistema notifica o Guard sobre instalações e atualizações. Se uma instalação incremental via ADB tornar o APK de um módulo invisível ao daemon do Vector, o Guard usa acesso root para espelhar o APK no namespace de montagem do daemon e verifica a cópia em relação ao original.
- **Retenção e limpeza de espelhos** — mantém os espelhos após reinicializações suaves enquanto o daemon permanecer ativo e remove cópias obsoletas em atualizações completas normais ou na desinstalação completa de um módulo.
- **Suporte a recarregamento a quente** — atualizações do próprio Vector Broadcast Guard podem reaplicar os hooks com segurança por meio do hot reload do Vector.

A possibilidade de recarregamento a quente imediato após uma atualização também depende do suporte de cada módulo.

## Requisitos

- Android 17 (API 37) ou superior em `arm64-v8a` (`minSdk = 37`, `targetSdk = 37`)
- Vector oficial (libxposed API 102)
- Escopo configurado para o framework do sistema (`system`)
- Acesso root é obrigatório para espelhar APKs após instalações incrementais.

## Instalação

1. Instale o APK de lançamento assinado pelo [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) ou em [Releases](https://github.com/OneUI-Mods/VectorBroadcastGuard/releases).
2. Ative **Vector Broadcast Guard** na lista de módulos do Vector e aplique-o ao framework do sistema (`system`).
3. Faça uma reinicialização suave para que o framework do sistema carregue o módulo.
4. Conceda acesso root ao **Vector Broadcast Guard** no KernelSU ou em outro gerenciador de root.

Por ser um módulo headless, nenhum aplicativo de configurações ou ícone aparecerá na tela inicial após a instalação.

## Idiomas suportados

O Vector Broadcast Guard é um módulo headless sem interface de aplicativo, mas sua documentação README está disponível em **10 idiomas**:

- Japonês, inglês, coreano, chinês simplificado, chinês tradicional, russo, português (Brasil), indonésio, turco e espanhol

Use a barra de seleção de idiomas no topo da página para ler a documentação no idioma desejado.

## Compatibilidade e proteção contra bootloop

**Análise DexKit por recurso** — o Guard verifica a estrutura dos métodos-alvo de cada recurso e ativa apenas aqueles que passam na verificação, sem restrições por modelo de dispositivo ou compilação específica. Inicializações normais reutilizam um cache persistente; a análise só é repetida quando o cache fica inválido, como após atualizações de SO, firmware ou do módulo.

**Proteção contra bootloop** — o `SystemServerCrashGuard` persiste o estado de inicialização do `system_server` e o marca como íntegro 50 segundos após iniciar. Se encerrar antes disso três vezes seguidas com intervalos de até 600 segundos entre reinicializações, o Guard passa a ignorar automaticamente o registro de hooks na inicialização seguinte. O registro retorna automaticamente quando a versão do módulo, o `Build.FINGERPRINT` do sistema ou o contador de redefinição (`resetEpoch`) muda.

## Compilação

As compilações de lançamento usam R8 para reduzir o código DEX e os recursos e incluem bibliotecas nativas apenas para `arm64-v8a`, reduzindo o tamanho do APK e a memória ocupada pelo DEX residente no processo do sistema.

Execute os testes unitários e o lint e gere um APK de lançamento sem assinatura:

```sh
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
```

Para gerar, assinar com uma chave local e verificar o APK, execute:

```sh
tools/build-release.sh
```

## Apoie o desenvolvimento

Se este projeto é útil para você, considere apoiar meu trabalho pelo [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Apoie o desenvolvimento](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
