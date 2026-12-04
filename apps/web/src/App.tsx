import { BrowserRouter, Routes, Route, Navigate, Outlet } from 'react-router-dom';
import { AuthProvider, useAuth } from './contexts/AuthContext';
import AppLayout from './components/AppLayout';
import ErrorBoundary from './components/ErrorBoundary';
import Login from './routes/Login';
import ArticleList from './routes/ArticleList';
import ReadArticle from './routes/ReadArticle';
import You from './routes/You';
import Account from './routes/Account';
import Rss from './routes/Rss';
import Social from './routes/Social';
import Newsletters from './routes/Newsletters';
import Bookmarks from './routes/Bookmarks';
import About from './routes/About';

// Landing redirect: authenticated users go to their reading list, everyone else
// to login (mirrors the mobile RootNavigator's authenticated/unauthenticated split).
function RootRedirect() {
  const { isAuthenticated, isLoading } = useAuth();
  // Wait for the session check before redirecting, otherwise an authenticated
  // user landing on "/" is sent to /login (isAuthenticated is false until the
  // check resolves) and stranded there.
  if (isLoading) {
    return null;
  }
  return <Navigate to={isAuthenticated ? '/reads' : '/login'} replace />;
}

// Auth guard: holds rendering until the session check resolves, then redirects
// unauthenticated users to /login. Authenticated routes render via <Outlet />.
function RequireAuth() {
  const { isAuthenticated, isLoading } = useAuth();
  if (isLoading) {
    return null;
  }
  return isAuthenticated ? <Outlet /> : <Navigate to="/login" replace />;
}

export default function App() {
  return (
    <BrowserRouter>
      <ErrorBoundary>
        <AuthProvider>
          <Routes>
            <Route path="/" element={<RootRedirect />} />
            <Route path="/login" element={<Login />} />
            <Route element={<RequireAuth />}>
              <Route element={<AppLayout />}>
                <Route path="/feed" element={<ArticleList key="feed" list="feed" />} />
                <Route path="/feed/:id" element={<ReadArticle />} />
                <Route path="/reads" element={<ArticleList key="reads" list="reads" />} />
                <Route path="/reads/:id" element={<ReadArticle />} />
                <Route path="/you" element={<You />} />
                <Route path="/you/account" element={<Account />} />
                <Route path="/you/rss" element={<Rss />} />
                <Route path="/you/social" element={<Social />} />
                <Route path="/you/newsletters" element={<Newsletters />} />
                <Route path="/you/bookmarks" element={<Bookmarks />} />
                <Route path="/you/about" element={<About />} />
              </Route>
            </Route>
            <Route path="*" element={<RootRedirect />} />
          </Routes>
        </AuthProvider>
      </ErrorBoundary>
    </BrowserRouter>
  );
}
