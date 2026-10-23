package org.postgresql.ds.common;

import java.util.Hashtable;
import javax.naming.Context;
import javax.naming.Name;
import javax.naming.Reference;
import javax.naming.spi.ObjectFactory;

/**
 * pgjdbc-compatible JNDI {@link ObjectFactory} (N4.3) that turns a {@link Reference} produced by
 * {@link BaseDataSource#getReference()} back into the matching DataSource instance.
 */
public class PGObjectFactory implements ObjectFactory {

    /** Public no-arg constructor, required by the JNDI ObjectFactory contract; declared explicitly so the
     * exported API does not rest on an implicit one. */
    public PGObjectFactory() {}

    @Override
    public Object getObjectInstance(Object obj, Name name, Context nameCtx, Hashtable<?, ?> environment)
            throws Exception {
        if (!(obj instanceof Reference ref)) {
            return null;
        }
        // The Reference names the concrete DataSource class (including the legacy
        // jdbc2.optional aliases and the xa flavor); anything in the BaseDataSource
        // family restores the same way. Unknown classes yield null per the JNDI contract.
        // initialize=false: a class outside the family must not run its static initializer just
        // by being named in a Reference.
        Class<?> klass;
        try {
            klass = Class.forName(ref.getClassName(), false, PGObjectFactory.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            return null;
        }
        if (!BaseDataSource.class.isAssignableFrom(klass)) {
            return null;
        }
        BaseDataSource ds = (BaseDataSource) klass.getDeclaredConstructor().newInstance();
        ds.setFromReference(ref);
        return ds;
    }
}
