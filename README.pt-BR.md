# Distributed Order Saga Lab

[![Order Saga CI](https://github.com/PedroOliveira15/distributed-order-saga-lab/actions/workflows/verify.yml/badge.svg?branch=main&event=push)](https://github.com/PedroOliveira15/distributed-order-saga-lab/actions/workflows/verify.yml) · [English](README.md)

**O que acontece quando o pagamento é aprovado, a entrega é recusada e o serviço de pagamentos está fora do ar?** Este laboratório em Kotlin e Spring Boot interrompe o contêiner de pagamentos depois da cobrança e antes da resposta da expedição. O coordenador mantém a reserva de estoque até receber a confirmação do estorno. Mesmo com duas entregas do comando de estorno, o sistema registra apenas uma devolução do valor.

Quatro processos Java independentes trocam mensagens pelo **Apache Kafka**. Cada serviço tem seu próprio banco **PostgreSQL**. Os quatro usam o mesmo JAR para Java 21, com uma função diferente por processo. As regras de estoque, pagamento e entrega são simuladas com dados fictícios.

```mermaid
flowchart LR
    Client[Solicitação] -->|pedido| O[Pedidos]
    O <-->|reservar / liberar| I[Estoque]
    O <-->|cobrar / estornar| P[Pagamentos]
    O <-->|agendar| S[Expedição]
    O -->|resultado| R[Eventos finais]
```

Cada seta representa uma comunicação via Kafka. A [máquina de estados](src/main/kotlin/dev/pedro/saga/domain/OrderFlow.kt) determina a próxima ação. O [consumidor](src/main/kotlin/dev/pedro/saga/messaging/DeliveryListener.kt) grava o recebimento, a alteração de negócio e a mensagem de saída em uma transação local. Se o [publicador](src/main/kotlin/dev/pedro/saga/messaging/OutboxPublisher.kt) falhar após o envio, a mensagem poderá chegar novamente. O serviço que a recebe identifica a repetição pelo pedido e pela operação.

## Quatro pedidos, quatro resultados

| Pedido | Cenário | Evento final | Efeito verificado |
| --- | --- | --- | --- |
| A100 | 2 unidades, entrega local | `COMPLETED` | Um envio agendado e cobrança de 2.500 centavos |
| B200 | 11 unidades, estoque inicial de 10 | `CANCELLED_STOCK` | Nenhuma tentativa de cobrança |
| C300 | 5 unidades, pagamento recusado | `CANCELLED_PAYMENT` | As 5 unidades voltam ao estoque |
| D400 | 3 unidades, destino não atendido | `CANCELLED_SHIPPING` | Estorno de 3.750 centavos antes da liberação das 3 unidades |

O teste lê os quatro eventos finais do Kafka e os compara com os registros nos bancos. Ao final, **8 das 10 unidades ficam disponíveis** e o saldo líquido simulado é de **2.500 centavos**. O roteiro também verifica cinco mensagens em quarentena e as permissões dos usuários de banco.

[Protocolo e decisões de arquitetura](docs/protocol.md) · [Evidências e simulação de falhas](docs/verification.md) · [Limites de segurança](SECURITY.md) (documentação técnica em inglês)

## 1. Baixe o projeto

```sh
git clone https://github.com/PedroOliveira15/distributed-order-saga-lab.git
cd distributed-order-saga-lab
```

Se preferir, [baixe o ZIP](https://github.com/PedroOliveira15/distributed-order-saga-lab/archive/refs/heads/main.zip), extraia o conteúdo e abra um terminal na pasta `distributed-order-saga-lab-main`. Verifique se ela contém `pom.xml` e `compose.yaml`.

## 2. Confira os pré-requisitos

Use JDK 21, Maven 3.9 ou superior, PowerShell 7.4 ou superior (`pwsh`) e Docker em execução com contêineres Linux e Compose v2. O Git é opcional para quem baixar o ZIP. A primeira execução precisa de internet para baixar dependências e imagens.

```sh
java -version
mvn -version
pwsh -Version
docker info
docker compose version
```

Confira se o Maven está usando Java 21. No Windows, inicie o Docker Desktop antes do teste completo. O próprio roteiro sobe Kafka e PostgreSQL. Você pode executar tudo sem credenciais de nuvem ou conta de pagamentos.

## 3. Execute a demonstração completa

Na raiz do projeto, use o mesmo comando em Windows, macOS ou Linux.

```sh
pwsh -NoProfile -File ./scripts/verify.ps1
```

O [roteiro de verificação](scripts/verify.ps1) executa **27 testes em Kotlin**, gera o JAR, cria um ambiente temporário e envia os [pedidos de exemplo](fixtures/orders.txt). Depois interrompe e reinicia Pagamentos, força o reenvio do estorno e confere os lançamentos, o estoque e os resultados no Kafka. O primeiro download pode levar alguns minutos. Ao terminar, o roteiro remove os contêineres, a rede, os volumes e as imagens locais dos serviços da demonstração.

Estas linhas indicam que os testes de recuperação e a leitura final passaram.

```text
PASS | Payments stopped | D400 waiting for a refund | 5 units available
PASS | Payments restarted | D400 refunded 3750 cents before releasing 3 units
PASS | Two refund deliveries, one reversal | Net 2500 cents | 8 units available
PASS | Kafka terminal events | A100|COMPLETED,B200|CANCELLED_STOCK,C300|CANCELLED_PAYMENT,D400|CANCELLED_SHIPPING
```

Para rodar apenas os testes em Kotlin e gerar o JAR, sem Docker nem PowerShell, use o Maven.

```sh
mvn -B -ntp -C "-DfailIfNoTests=true" clean verify
```

O resultado esperado é `Tests run: 27, Failures: 0, Errors: 0, Skipped: 0` e `BUILD SUCCESS`. Se quiser rodar a integração depois, acrescente `-SkipBuild` ao comando do PowerShell.

## Segurança e limites

O [GitHub Actions](https://github.com/PedroOliveira15/distributed-order-saga-lab/actions/workflows/verify.yml) executa as duas etapas em Linux com permissão de leitura do repositório. As senhas locais são aleatórias a cada execução. A rede isolada do Compose não publica portas. O Kafka usa texto sem criptografia nessa rede local. Use somente dados fictícios.

A entrega ocorre **pelo menos uma vez**, com efeitos idempotentes no banco. O laboratório não usa um provedor real de pagamentos, cancelamento automático por tempo limite ou vários brokers para alta disponibilidade. Se um participante ficar indisponível, o pedido permanecerá pendente. Veja [como diagnosticar falhas](docs/verification.md#troubleshooting) e [o que avaliar para produção](SECURITY.md).
