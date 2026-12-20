import { createBrowserRouter } from 'react-router-dom'
import AppShell from '@/components/layout/AppShell'
import AuthLayout from '@/components/layout/AuthLayout'
import ProtectedRoute from './guards/ProtectedRoute'
import SpaceManagerRoute from './guards/SpaceManagerRoute'
import SuperAdminRoute from './guards/SuperAdminRoute'
import GuestRoute from './guards/GuestRoute'
import LoginPage from '@/pages/auth/LoginPage'
import SignupPage from '@/pages/auth/SignupPage'
import PasswordFindPage from '@/pages/auth/PasswordFindPage'
import PasswordResetPage from '@/pages/auth/PasswordResetPage'
import HomePage from '@/pages/home/HomePage'
import CalendarPage from '@/pages/calendar/CalendarPage'
import SearchPage from '@/features/search/pages/SearchPage'
import AdminSchedulePage from '@/pages/admin/AdminSchedulePage'
import ForbiddenPage from '@/pages/ForbiddenPage'
import NotFoundPage from '@/pages/NotFoundPage'
import DocumentListPage from '@/features/document/pages/DocumentListPage'
import SourceDocumentListPage from '@/features/document/pages/SourceDocumentListPage'
import SourceDocumentDetailPage from '@/features/document/pages/SourceDocumentDetailPage'
import AiJobQueuePage from '@/features/document/pages/AiJobQueuePage'
import AiJobProgressPage from '@/features/document/pages/AiJobProgressPage'
import AiJobSummaryPage from '@/features/document/pages/AiJobSummaryPage'
import AiJobSummaryListPage from '@/features/document/pages/AiJobSummaryListPage'
import DocumentCategoryPage from '@/features/document/pages/DocumentCategoryPage'
import DeletedDocumentsPage from '@/features/document/pages/DeletedDocumentsPage'
import WikiPage from '@/features/wiki/pages/WikiPage'
import EmployeeListPage from '@/features/member/pages/EmployeeListPage'
import EmployeeDetailPage from '@/features/member/pages/EmployeeDetailPage'
import EmployeeEditPage from '@/features/member/pages/EmployeeEditPage'
import SignupRequestsPage from '@/features/member/pages/SignupRequestsPage'
import DepartmentManagementPage from '@/features/department/pages/DepartmentManagementPage'
import VersionRetentionPage from '@/features/document/pages/VersionRetentionPage'
import InquiryManagementPage from '@/features/inquiry/pages/InquiryManagementPage'
import InquiryDetailPage from '@/features/inquiry/pages/InquiryDetailPage'
import EmployeeInquiriesPage from '@/features/inquiry/pages/EmployeeInquiriesPage'
import CreateInquiryPage from '@/features/inquiry/pages/CreateInquiryPage'
import MyProfilePage from '@/features/me/pages/MyProfilePage'
import MyDocumentsPage from '@/features/document/pages/MyDocumentsPage'
import DocumentReviewPage from '@/features/document/pages/DocumentReviewPage'
import SpaceListPage from '@/features/space/pages/SpaceListPage'
import SpaceDetailPage from '@/features/space/pages/SpaceDetailPage'
import SpaceFinderPage from '@/features/space/pages/SpaceFinderPage'
import ActivityLogPage from '@/features/activity/pages/ActivityLogPage'

// 라우트 레벨 접근 제어:
//  - GuestRoute:        비로그인 전용(로그인 화면)
//  - ProtectedRoute:    로그인한 모든 사람
//  - SpaceManagerRoute: 공간을 하나라도 관리하는 사람(최고관리자 포함)
//  - SuperAdminRoute:   최고관리자
export const router = createBrowserRouter([
  {
    element: <GuestRoute />,
    children: [
      {
        element: <AuthLayout />,
        children: [
          { path: '/login', element: <LoginPage /> },
          { path: '/signup', element: <SignupPage /> },
          { path: '/password/find', element: <PasswordFindPage /> },
          { path: '/password/reset', element: <PasswordResetPage /> },
        ],
      },
    ],
  },
  {
    element: <ProtectedRoute />,
    children: [
      {
        element: <AppShell />,
        children: [
          { index: true, element: <HomePage /> },
          { path: 'search', element: <SearchPage /> },
          { path: 'calendar', element: <CalendarPage /> },
          { path: 'wiki', element: <WikiPage /> },
          { path: 'wiki/:wikiId', element: <WikiPage /> },
          { path: 'me', element: <MyProfilePage /> },
          { path: 'my-documents', element: <MyDocumentsPage /> },
          { path: 'spaces', element: <SpaceListPage /> },
          { path: 'spaces/find', element: <SpaceFinderPage /> },
          { path: 'spaces/:scopeKey', element: <SpaceDetailPage /> },
          { path: 'inquiries', element: <EmployeeInquiriesPage /> },
          { path: 'inquiries/new', element: <CreateInquiryPage /> },
          {
            element: <SuperAdminRoute />,
            children: [
              { path: 'admin/users', element: <EmployeeListPage /> },
              { path: 'admin/users/:userId', element: <EmployeeDetailPage /> },
              { path: 'admin/users/:userId/edit', element: <EmployeeEditPage /> },
              { path: 'admin/signup-requests', element: <SignupRequestsPage /> },
              { path: 'admin/departments', element: <DepartmentManagementPage /> },
              { path: 'admin/storage', element: <VersionRetentionPage /> },
            ],
          },
          {
            element: <SpaceManagerRoute />,
            children: [
              { path: 'admin/reviews', element: <DocumentReviewPage /> },
              { path: 'admin/activity', element: <ActivityLogPage /> },
              { path: 'admin/inquiries', element: <InquiryManagementPage /> },
              { path: 'admin/inquiries/:inquiryId', element: <InquiryDetailPage /> },
              { path: 'admin/schedules', element: <AdminSchedulePage /> },
              { path: 'admin/documents', element: <DocumentListPage /> },
              { path: 'admin/documents/source', element: <SourceDocumentListPage /> },
              { path: 'admin/documents/source/:documentId', element: <SourceDocumentDetailPage /> },
              { path: 'admin/documents/jobs/:jobId', element: <AiJobQueuePage /> },
              { path: 'admin/documents/jobs/:jobId/progress', element: <AiJobProgressPage /> },
              { path: 'admin/documents/jobs/:jobId/summary', element: <AiJobSummaryPage /> },
              { path: 'admin/documents/summaries', element: <AiJobSummaryListPage /> },
              { path: 'admin/documents/categories', element: <DocumentCategoryPage /> },
              { path: 'admin/documents/deleted', element: <DeletedDocumentsPage /> },
            ],
          },
        ],
      },
    ],
  },
  { path: '/403', element: <ForbiddenPage /> },
  { path: '*', element: <NotFoundPage /> },
])
