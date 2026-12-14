/*

   Derby - Class 
       org.apache.derbyTesting.functionTests.tests.jdbcapi.LDAPSearchFilterEscapingTest

   Licensed to the Apache Software Foundation (ASF) under one or more
   contributor license agreements.  See the NOTICE file distributed with
   this work for additional information regarding copyright ownership.
   The ASF licenses this file to You under the Apache License, Version 2.0
   (the "License"); you may not use this file except in compliance with
   the License.  You may obtain a copy of the License at

      http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License.

 */

package org.apache.derbyTesting.functionTests.tests.jdbcapi;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Hashtable;
import java.util.Iterator;
import java.util.List;
import javax.naming.Context;
import javax.naming.Name;
import javax.naming.NameParser;
import javax.naming.NamingEnumeration;
import javax.naming.NamingException;
import javax.naming.directory.BasicAttributes;
import javax.naming.directory.DirContext;
import javax.naming.directory.SearchResult;
import javax.naming.ldap.LdapName;
import javax.naming.spi.InitialContextFactory;
import javax.sql.DataSource;
import junit.framework.Test;
import org.apache.derbyTesting.junit.BaseJDBCTestCase;
import org.apache.derbyTesting.junit.BaseTestSuite;
import org.apache.derbyTesting.junit.JDBC;
import org.apache.derbyTesting.junit.JDBCDataSource;
import org.apache.derbyTesting.junit.SecurityManagerSetup;
import org.apache.derbyTesting.junit.TestConfiguration;

/**
 * DERBY-7147: the user name a client logs in with is escaped (RFC 2254)
 * before LDAP authentication puts it into the search filter. No LDAP server
 * is needed: the database's java.naming.factory.initial names a context
 * factory of this test that records the filters it is asked to search for.
 */
public class LDAPSearchFilterEscapingTest extends BaseJDBCTestCase {

    private static final List<String> FILTERS =
        Collections.synchronizedList(new ArrayList<String>());

    public LDAPSearchFilterEscapingTest(String name) {
        super(name);
    }

    public static Test suite() {
        if (JDBC.vmSupportsJSR169())
            return new BaseTestSuite(
                "LDAPSearchFilterEscapingTest - cannot" +
                " run with JSR169 - missing functionality for " +
                "org.apache.derby.iapi.jdbc.AuthenticationService");

        BaseTestSuite suite = new BaseTestSuite("LDAPSearchFilterEscapingTest");
        suite.addTest(new LDAPSearchFilterEscapingTest(
                "testLoginNameIsEscapedInSearchFilter"));
        // The context factory is loaded by JNDI on behalf of the engine:
        // run without a security manager, as InvalidLDAPServerAuthenticationTest does.
        return SecurityManagerSetup.noSecurityManager(
            TestConfiguration.singleUseDatabaseDecoratorNoShutdown(suite));
    }

    private void setDatabaseProperty(
            String propertyName, String value, Connection conn)
    throws SQLException {
        CallableStatement setDBP =  conn.prepareCall(
        "CALL SYSCS_UTIL.SYSCS_SET_DATABASE_PROPERTY(?, ?)");
        setDBP.setString(1, propertyName);
        setDBP.setString(2, value);
        setDBP.execute();
        setDBP.close();
    }

    public void testLoginNameIsEscapedInSearchFilter() throws SQLException {
        Connection conn = getConnection();
        setDatabaseProperty("derby.connection.requireAuthentication", "true", conn);
        setDatabaseProperty("derby.authentication.provider", "LDAP", conn);
        setDatabaseProperty("derby.authentication.server", "ldap://localhost", conn);
        setDatabaseProperty("derby.authentication.ldap.searchBase", "o=example", conn);
        setDatabaseProperty("derby.authentication.ldap.searchFilter",
                "(&(objectClass=inetOrgPerson)(uid=%USERNAME%))", conn);
        setDatabaseProperty(Context.INITIAL_CONTEXT_FACTORY,
                RecordingContextFactory.class.getName(), conn);
        commit();
        conn.setAutoCommit(true);
        conn.close();
        // shutdown the database, so the properties take effect
        TestConfiguration.getCurrent().shutdownDatabase();
        String dbName = TestConfiguration.getCurrent().getDefaultDatabaseName();
        DataSource ds = JDBCDataSource.getDataSource(dbName);

        FILTERS.clear();
        try {
            // A delimited identifier: the session user must parse as one
            // before authentication runs.
            ds.getConnection("\"a*b(c)\\d\"", "secret").close();
        } catch (SQLException se) {
            // The outcome of the login is not what this test checks.
            println("login failed: " + se.getMessage());
        }

        assertEquals("search filters", 1, FILTERS.size());
        assertEquals(
            "(&(objectClass=inetOrgPerson)(uid=\"a\\2ab\\28c\\29\\5cd\"))",
            FILTERS.get(0));
    }

    /**
     * Hands out directory contexts that record every search filter and
     * find one entry for it; any bind succeeds.
     */
    public static class RecordingContextFactory
            implements InitialContextFactory {
        public Context getInitialContext(Hashtable<?, ?> environment) {
            return (Context) Proxy.newProxyInstance(
                RecordingContextFactory.class.getClassLoader(),
                new Class<?>[] { DirContext.class },
                new InvocationHandler() {
                    public Object invoke(Object proxy, Method m, Object[] args)
                            throws NamingException {
                        if (m.getName().equals("search") && args.length == 3
                                && args[1] instanceof String) {
                            FILTERS.add((String) args[1]);
                            List<SearchResult> hits = new ArrayList<SearchResult>();
                            hits.add(new SearchResult(
                                "uid=someone", null, new BasicAttributes()));
                            return new ListEnumeration(hits.iterator());
                        }
                        if (m.getName().equals("getNameParser")) {
                            return new NameParser() {
                                public Name parse(String name)
                                        throws NamingException {
                                    return new LdapName(name);
                                }
                            };
                        }
                        return null;
                    }
                });
        }
    }

    private static class ListEnumeration
            implements NamingEnumeration<SearchResult> {
        private final Iterator<SearchResult> it;
        ListEnumeration(Iterator<SearchResult> it) { this.it = it; }
        public boolean hasMore() { return it.hasNext(); }
        public SearchResult next() { return it.next(); }
        public boolean hasMoreElements() { return it.hasNext(); }
        public SearchResult nextElement() { return it.next(); }
        public void close() { }
    }
}
