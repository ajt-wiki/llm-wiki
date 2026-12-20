import { useState } from 'react'
import { useMutation } from '@tanstack/react-query'
import { Button, Input, useToast } from '@/components/ui'
import FactList from '@/components/ui/FactList'
import SettingsSection from '@/components/layout/SettingsSection'
import { useAuth } from '@/hooks/useAuth'
import { AccountText, MemberSpaces, RoleText } from '@/features/member/components/MemberUi'
import { dayLabel } from '@/shared/lib/dateLabel'
import { PASSWORD_HINT, passwordSchema } from '@/shared/validation/common'
import { changeMyPassword } from '../api'


export default function MyProfilePage() {
  const { user } = useAuth()
  const toast = useToast()
  const [currentPassword, setCurrentPassword] = useState('')
  const [newPassword, setNewPassword] = useState('')
  const [confirmPassword, setConfirmPassword] = useState('')

  const passwordMutation = useMutation({
    mutationFn: () => changeMyPassword(currentPassword, newPassword),
    onSuccess: () => {
      setCurrentPassword('')
      setNewPassword('')
      setConfirmPassword('')
      toast.success('비밀번호를 바꿨습니다. 다른 기기에서는 다시 로그인해 주세요.')
    },
    onError: (error) => toast.error(error.message ?? '비밀번호를 바꾸지 못했습니다.'),
  })

  const passwordFormatValid = passwordSchema.safeParse(newPassword).success
  const passwordMatches = newPassword === confirmPassword
  const canChangePassword = currentPassword && passwordFormatValid && passwordMatches

  return (
    <div>
      <SettingsSection title="내 계정" description="이름과 부서, 역할은 최고관리자가 바꿉니다.">
        <FactList
          items={[
            ['이름', user?.name],
            ['이메일', user?.email],
            ['부서', user?.department?.name],
            ['사번', user?.employeeNo],
            ['역할', <RoleText key="role" role={user?.role} />],
            ['들어가 있는 공간', <MemberSpaces key="spaces" spaces={user?.spaces} />],
            ['계정', <AccountText key="status" status={user?.accountStatus} />],
            ['만든 날', dayLabel(user?.createdAt) || null],
          ]}
        />
      </SettingsSection>

      <SettingsSection title="비밀번호 바꾸기" description={`${PASSWORD_HINT}으로 정합니다.`}>
        <form
          className="max-w-sm space-y-4"
          onSubmit={(event) => {
            event.preventDefault()
            if (canChangePassword) passwordMutation.mutate()
          }}
        >
          <Input
            type="password"
            label="지금 비밀번호"
            value={currentPassword}
            onChange={(event) => setCurrentPassword(event.target.value)}
            autoComplete="current-password"
          />
          <Input
            type="password"
            label="새 비밀번호"
            value={newPassword}
            onChange={(event) => setNewPassword(event.target.value)}
            autoComplete="new-password"
            error={newPassword && !passwordFormatValid ? `${PASSWORD_HINT} 적어 주세요.` : undefined}
          />
          <Input
            type="password"
            label="새 비밀번호 한 번 더"
            value={confirmPassword}
            onChange={(event) => setConfirmPassword(event.target.value)}
            autoComplete="new-password"
            error={confirmPassword && !passwordMatches ? '새 비밀번호와 다릅니다.' : undefined}
          />
          <Button type="submit" disabled={!canChangePassword} loading={passwordMutation.isPending}>
            비밀번호 바꾸기
          </Button>
        </form>
      </SettingsSection>
    </div>
  )
}
