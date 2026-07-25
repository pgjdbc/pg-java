package org.postgresql.client.protocol.message;

/**
 * A decoded backend (server-to-client) protocol message.
 *
 * <p>Sealed over the full backend message set so callers (notably the decoder facade
 * and the core executor) can switch over it exhaustively. {@link CopyData} and
 * {@link CopyDone} also implement {@link FrontendMessage}: their wire form is the same
 * in both directions.
 */
public sealed interface BackendMessage
        permits AuthenticationRequest,
                BackendKeyData,
                BindComplete,
                CloseComplete,
                CommandComplete,
                CopyBothResponse,
                CopyData,
                CopyDone,
                CopyInResponse,
                CopyOutResponse,
                DataRow,
                EmptyQueryResponse,
                ErrorResponse,
                FunctionCallResponse,
                NegotiateProtocolVersion,
                NoData,
                NoticeResponse,
                NotificationResponse,
                ParameterDescription,
                ParameterStatus,
                ParseComplete,
                PortalSuspended,
                ReadyForQuery,
                RowDescription {}
