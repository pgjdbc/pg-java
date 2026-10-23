package org.postgresql.client.core.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.security.AlgorithmParameters;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PSSParameterSpec;
import org.junit.jupiter.api.Test;

/** The tls-server-end-point hash follows the certificate's signature hash, PSS included. */
class TlsChannelBindingHashTest {

    private static byte[] pss(String digest, MGF1ParameterSpec mgf, int saltLength) throws Exception {
        AlgorithmParameters parameters = AlgorithmParameters.getInstance("RSASSA-PSS");
        parameters.init(new PSSParameterSpec(digest, "MGF1", mgf, saltLength, 1));
        return parameters.getEncoded();
    }

    @Test
    void pssUsesTheHashFromItsParameters() throws Exception {
        String oid = "1.2.840.113549.1.1.10";
        assertEquals(
                "SHA-384",
                TlsChannelBinding.hashAlgorithmFor("RSASSA-PSS", oid, pss("SHA-384", MGF1ParameterSpec.SHA384, 48)));
        assertEquals(
                "SHA-512",
                TlsChannelBinding.hashAlgorithmFor("RSASSA-PSS", oid, pss("SHA-512", MGF1ParameterSpec.SHA512, 64)));
        assertEquals(
                "SHA-256",
                TlsChannelBinding.hashAlgorithmFor("RSASSA-PSS", oid, pss("SHA-256", MGF1ParameterSpec.SHA256, 32)));
        // PSS with SHA-1 is upgraded like any SHA-1 signature.
        assertEquals(
                "SHA-256",
                TlsChannelBinding.hashAlgorithmFor("RSASSA-PSS", oid, pss("SHA-1", MGF1ParameterSpec.SHA1, 20)));
    }

    @Test
    void namedSignaturesAreUnchanged() {
        assertEquals("SHA-384", TlsChannelBinding.hashAlgorithmFor("SHA384withRSA", "1.2.840.113549.1.1.12", null));
        assertEquals("SHA-256", TlsChannelBinding.hashAlgorithmFor("SHA1withRSA", "1.2.840.113549.1.1.5", null));
        assertEquals(
                "SHA-256",
                TlsChannelBinding.hashAlgorithmFor("RSASSA-PSS", "1.2.840.113549.1.1.10", new byte[] {1, 2}));
    }
}
