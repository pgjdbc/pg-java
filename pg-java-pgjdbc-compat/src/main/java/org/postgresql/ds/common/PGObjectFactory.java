package org.postgresql.ds.common;

import java.util.Hashtable;
import javax.naming.Context;
import javax.naming.Name;
import javax.naming.Reference;
import javax.naming.spi.ObjectFactory;
import org.postgresql.ds.PGConnectionPoolDataSource;
import org.postgresql.ds.PGSimpleDataSource;

/**
 * pgjdbc-compatible JNDI {@link ObjectFactory} (N4.3) that turns a {@link Reference} produced by
 * {@link BaseDataSource#getReference()} back into the matching DataSource instance.
 */
public class PGObjectFactory implements ObjectFactory {

    @Override
    public Object getObjectInstance(Object obj, Name name, Context nameCtx, Hashtable<?, ?> environment)
            throws Exception {
        if (!(obj instanceof Reference ref)) {
            return null;
        }
        String className = ref.getClassName();
        BaseDataSource ds;
        if (className.equals(PGSimpleDataSource.class.getName())) {
            ds = new PGSimpleDataSource();
        } else if (className.equals(PGConnectionPoolDataSource.class.getName())) {
            ds = new PGConnectionPoolDataSource();
        } else if (className.equals("org.postgresql.xa.PGXADataSource")) {
            ds = (BaseDataSource)
                    Class.forName(className).getDeclaredConstructor().newInstance();
        } else {
            return null;
        }
        ds.setFromReference(ref);
        return ds;
    }
}
